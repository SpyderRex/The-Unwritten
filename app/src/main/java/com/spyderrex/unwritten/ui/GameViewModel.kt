package com.spyderrex.unwritten.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.spyderrex.unwritten.data.ErrKind
import com.spyderrex.unwritten.data.FALLBACK_MODELS
import com.spyderrex.unwritten.data.Friendly
import com.spyderrex.unwritten.data.ORException
import com.spyderrex.unwritten.data.OpenRouterClient
import com.spyderrex.unwritten.data.UsageTracker
import com.spyderrex.unwritten.data.assignRoles
import com.spyderrex.unwritten.game.Engine
import com.spyderrex.unwritten.game.GameRuleException
import com.spyderrex.unwritten.game.GameState
import com.spyderrex.unwritten.game.TurnResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Screen { TITLE, NEW, GAME, SETTINGS, HELP }

class GameViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("unwritten", Context.MODE_PRIVATE)
    private val usage = UsageTracker(prefs)
    private val client = OpenRouterClient(prefs.getString("api_key", "") ?: "", usage)
    private val engine = Engine(client, File(app.filesDir, "save.json"))
    private val mutex = Mutex()
    private var job: Job? = null
    private var lastRequest: (suspend () -> TurnResult)? = null
    private val backStack = ArrayDeque<Screen>()

    // ---- UI state
    var screen by mutableStateOf(Screen.TITLE); private set
    var game by mutableStateOf<GameState?>(null); private set
    var busy by mutableStateOf(false); private set
    var busyText by mutableStateOf(""); private set
    var error by mutableStateOf<String?>(null); private set
    var errorIsKey by mutableStateOf(false); private set
    var canRetry by mutableStateOf(false); private set
    var flash by mutableStateOf<String?>(null)
    var hasSave by mutableStateOf(false); private set

    var apiKey by mutableStateOf(prefs.getString("api_key", "") ?: ""); private set
    var keyStatus by mutableStateOf(""); private set
    var modelStatus by mutableStateOf(""); private set
    var models by mutableStateOf<List<String>>(emptyList()); private set
    var roles by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var textScale by mutableFloatStateOf(prefs.getFloat("text_scale", 1f)); private set
    var usedToday by mutableIntStateOf(0); private set
    var dailyLimit by mutableIntStateOf(usage.limit); private set

    init {
        models = loadList("models").ifEmpty { FALLBACK_MODELS }
        roles = loadMap("roles").takeIf { it.values.any { v -> v.isNotBlank() } } ?: assignRoles(models)
        engine.allModels = models
        engine.roles = roles
        refreshCounters()
        keyStatus = if (apiKey.isNotBlank()) "Key saved (ends ...${apiKey.takeLast(4)})." else "No key saved yet."
        if (apiKey.isBlank()) {
            backStack.addLast(Screen.TITLE); screen = Screen.SETTINGS
        }
        if (System.currentTimeMillis() - prefs.getLong("models_time", 0L) > 86_400_000L) {
            refreshModels(silent = true)
        }
    }

    // ------------------------------------------------------------ navigation
    fun go(to: Screen) {
        if (to == screen) return
        backStack.addLast(screen)
        screen = to
        refreshCounters()
    }

    /** Returns false when there is nowhere to go back to (app should close). */
    fun back(): Boolean {
        if (screen == Screen.TITLE) return false
        if (screen == Screen.GAME) {
            backStack.clear(); screen = Screen.TITLE; refreshCounters(); return true
        }
        var prev = backStack.removeLastOrNull() ?: Screen.TITLE
        if (prev == Screen.GAME && game == null) prev = Screen.TITLE
        screen = prev
        refreshCounters()
        return true
    }

    private fun refreshCounters() {
        usedToday = usage.used
        dailyLimit = usage.limit
        hasSave = (engine.state?.let { !it.gameOver } ?: false) || engine.hasActiveSave()
    }

    // ------------------------------------------------------------ game flow
    fun continueGame() {
        if (busy) return
        if (engine.state == null || engine.state?.gameOver == true) {
            if (!engine.load()) {
                flash = "The save file couldn't be read. Start a new story."
                return
            }
        }
        error = null
        publish()
        backStack.clear(); backStack.addLast(Screen.TITLE)
        screen = Screen.GAME
    }

    fun startNewGame(name: String, origin: String) {
        if (busy) return
        if (apiKey.isBlank()) {
            flash = "Add your OpenRouter API key in Settings first."
            go(Screen.SETTINGS); return
        }
        engine.deleteSave()
        engine.newState(name, origin)
        publish()
        backStack.clear(); backStack.addLast(Screen.TITLE)
        screen = Screen.GAME
        runTurn { engine.takeTurn(Engine.BEGIN, false, ::status) }
    }

    fun sendAction(text: String, rewrite: Boolean) {
        if (busy || text.isBlank()) return
        runTurn { engine.takeTurn(text, rewrite, ::status) }
    }

    fun resolveRevision(accept: Boolean) {
        runTurn(retryable = false) {
            engine.resolveRevision(accept, ::status)
            TurnResult()
        }
    }

    fun retry() {
        val r = lastRequest ?: return
        runTurn(block = r)
    }

    fun cancel() {
        job?.cancel()
    }

    fun dismissError() {
        error = null; canRetry = false; lastRequest = null
    }

    fun endAndStartOver() {
        engine.deleteSave()
        engine.state = null
        game = null
        refreshCounters()
        backStack.clear(); backStack.addLast(Screen.TITLE)
        screen = Screen.NEW
    }

    fun scoreLine(): String = engine.scoreLine()

    private fun status(msg: String) {
        viewModelScope.launch(Dispatchers.Main) { if (busy) busyText = msg }
    }

    private fun runTurn(retryable: Boolean = true, block: suspend () -> TurnResult) {
        if (busy) return
        lastRequest = if (retryable) block else null
        busy = true
        error = null
        canRetry = false
        busyText = "The Narrator is writing"
        job = viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) { mutex.withLock { block() } }
                lastRequest = null
                if (res.pageFound) flash = "A Lost Page! (${engine.state?.pages ?: 0}/7)"
                if (res.editor) flash = "The Editor has written in the margin."
            } catch (e: CancellationException) {
                // cancelled by the player: nothing changed, choices come back
            } catch (e: GameRuleException) {
                error = e.message
                lastRequest = null
            } catch (e: ORException) {
                error = e.message
                errorIsKey = e.kind == ErrKind.AUTH
                canRetry = lastRequest != null && e.kind != ErrKind.AUTH
            } catch (e: Exception) {
                error = Friendly.UNKNOWN + " (" + e.javaClass.simpleName + ")"
                canRetry = lastRequest != null
            } finally {
                busy = false
                busyText = ""
                publish()
            }
        }
    }

    private fun publish() {
        game = engine.state?.copy()
        refreshCounters()
    }

    // ------------------------------------------------------------ settings
    fun saveKey(raw: String) {
        val key = raw.trim().replace(" ", "").replace("\n", "")
        if (key.isNotEmpty() && !key.startsWith("sk-")) {
            keyStatus = "That doesn't look like an OpenRouter key (they start with sk-or-)."
            return
        }
        prefs.edit().putString("api_key", key).apply()
        apiKey = key
        client.apiKey = key
        keyStatus = if (key.isEmpty()) "Key removed." else "Key saved (ends ...${key.takeLast(4)}). Tap Test key to check it."
        if (error != null && errorIsKey) dismissError()
    }

    fun testKey(raw: String) {
        saveKey(raw)
        if (apiKey.isBlank()) return
        keyStatus = "Checking with OpenRouter..."
        viewModelScope.launch {
            keyStatus = try {
                val info = withContext(Dispatchers.IO) { client.checkKey() }
                buildString {
                    append("Key works.")
                    val label = info.optString("label")
                    if (label.isNotEmpty()) append(" Label: $label.")
                    if (info.has("is_free_tier")) {
                        append(if (info.optBoolean("is_free_tier")) " Free tier." else " Credits purchased.")
                    }
                    if (info.has("limit") && !info.isNull("limit")) {
                        append(" Credit limit: ${info.opt("limit")}, remaining: ${info.opt("limit_remaining")}.")
                    }
                }
            } catch (e: ORException) {
                e.message
            } catch (e: Exception) {
                Friendly.UNKNOWN
            }
        }
    }

    fun saveLimit(text: String) {
        val n = text.trim().toIntOrNull() ?: return
        usage.limit = n
        refreshCounters()
    }

    fun refreshModels(silent: Boolean = false) {
        if (!silent) modelStatus = "Asking OpenRouter for the current free models..."
        viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { client.listFreeModels() }
                if (list.isEmpty()) {
                    if (!silent) modelStatus = "OpenRouter returned no free models. Keeping the current list."
                    return@launch
                }
                models = list
                val fresh = assignRoles(list)
                val r = roles.toMutableMap()
                for (role in listOf("narrator", "editor", "archivist")) {
                    if (r[role] !in list) r[role] = fresh[role] ?: ""
                }
                roles = r
                engine.allModels = list
                engine.roles = r
                prefs.edit()
                    .putString("models", JSONArray(list).toString())
                    .putString("roles", JSONObject(r as Map<*, *>).toString())
                    .putLong("models_time", System.currentTimeMillis())
                    .apply()
                modelStatus = "${list.size} free models available."
            } catch (e: ORException) {
                if (!silent) modelStatus = e.message
            } catch (e: Exception) {
                if (!silent) modelStatus = Friendly.UNKNOWN
            }
        }
    }

    fun setRole(role: String, model: String) {
        val r = roles.toMutableMap()
        r[role] = model
        roles = r
        engine.roles = r
        prefs.edit().putString("roles", JSONObject(r as Map<*, *>).toString()).apply()
    }

    fun changeTextScale(v: Float) {
        textScale = v
        prefs.edit().putFloat("text_scale", v).apply()
    }

    private fun loadList(key: String): List<String> = try {
        val a = JSONArray(prefs.getString(key, "[]"))
        (0 until a.length()).map { a.getString(it) }
    } catch (e: Exception) {
        emptyList()
    }

    private fun loadMap(key: String): Map<String, String> = try {
        val o = JSONObject(prefs.getString(key, "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.optString(it) }
    } catch (e: Exception) {
        emptyMap()
    }
}
