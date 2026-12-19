package com.spyderrex.unwritten.data

import android.content.SharedPreferences
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

const val API_BASE = "https://openrouter.ai/api/v1"

/** Model families skipped during discovery (they gave trouble in past pipelines). */
val BLOCKLIST = listOf("gemma", "nemotron")

/** Substrings that push a model up the ranking. */
val PREFERENCE = listOf(
    "deepseek-chat", "deepseek-v3", "deepseek-r1", "llama-3.3-70b", "llama-4-maverick",
    "qwen3-235b", "kimi", "glm", "gpt-oss-120b", "mistral-small", "qwen3", "hermes",
    "llama", "mistral", "deepseek",
)

/** Used only until the first successful model refresh. */
val FALLBACK_MODELS = listOf(
    "deepseek/deepseek-chat-v3-0324:free",
    "meta-llama/llama-3.3-70b-instruct:free",
    "qwen/qwen3-235b-a22b:free",
    "mistralai/mistral-small-3.2-24b-instruct:free",
    "z-ai/glm-4.5-air:free",
    "openai/gpt-oss-20b:free",
)

enum class ErrKind { AUTH, CREDITS, QUOTA, BUDGET, RATE, NETWORK, MODEL, SERVER, CONTENT, MODERATION, UNKNOWN }

class ORException(val kind: ErrKind, override val message: String, val detail: String = "") :
    Exception(message) {
    val fatal: Boolean
        get() = kind in setOf(ErrKind.AUTH, ErrKind.CREDITS, ErrKind.QUOTA, ErrKind.BUDGET)
}

object Friendly {
    const val AUTH = "OpenRouter rejected the API key. Check it in Settings."
    const val CREDITS = "OpenRouter says the account needs credits (402)."
    const val QUOTA = "OpenRouter's daily free-model limit is used up. It resets at 6 pm Central (midnight UTC)."
    const val BUDGET = "You've reached the daily call limit set in Settings. It resets at 6 pm Central (midnight UTC)."
    const val RATE = "The free models are busy right now. Wait a minute and try again."
    const val NETWORK = "Couldn't reach OpenRouter. Check your connection and try again."
    const val TIMEOUT = "The model took too long to answer."
    const val MODEL = "None of the chosen models answered. Try Refresh models in Settings."
    const val SERVER = "OpenRouter's servers had a problem. Try again in a moment."
    const val CONTENT = "The models replied with nothing usable. Try again."
    const val MODERATION = "A model refused that request. Try a different action."
    const val UNKNOWN = "Something unexpected went wrong. Try again."
}

// ------------------------------------------------------------------ budget
/** Counts requests per UTC day (OpenRouter resets free limits at 00:00 UTC). */
class UsageTracker(private val prefs: SharedPreferences) {
    private val lock = Any()

    var limit: Int
        get() = prefs.getInt("daily_limit", 1000)
        set(v) {
            prefs.edit().putInt("daily_limit", v.coerceIn(1, 100000)).apply()
        }

    private fun today(): String {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date())
    }

    private fun roll() {
        if (prefs.getString("usage_date", "") != today()) {
            prefs.edit().putString("usage_date", today()).putInt("usage_count", 0).apply()
        }
    }

    val used: Int
        get() = synchronized(lock) { roll(); prefs.getInt("usage_count", 0) }

    val remaining: Int get() = (limit - used).coerceAtLeast(0)

    fun check(need: Int = 1) {
        if (remaining < need) throw ORException(ErrKind.BUDGET, Friendly.BUDGET)
    }

    fun add(n: Int = 1) = synchronized(lock) {
        roll()
        prefs.edit().putInt("usage_count", prefs.getInt("usage_count", 0) + n).apply()
    }

    fun markExhausted() = synchronized(lock) {
        roll()
        prefs.edit().putInt("usage_count", maxOf(prefs.getInt("usage_count", 0), limit)).apply()
    }
}

// ------------------------------------------------------------------ client
class OpenRouterClient(@Volatile var apiKey: String, val usage: UsageTracker) {

    private data class Resp(val status: Int, val body: String, val headers: Map<String, String>)

    private val deadModels = ConcurrentHashMap<String, Long>()
    private val cooldown = ConcurrentHashMap<String, Long>()

    /** Blocking HTTP call. Always call from Dispatchers.IO. */
    private fun request(method: String, path: String, body: String?, auth: Boolean, timeoutMs: Int): Resp {
        val conn = (URL(API_BASE + path).openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = method
            conn.connectTimeout = 20_000
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("HTTP-Referer", "https://spyderrex.com")
            conn.setRequestProperty("X-Title", "The Unwritten")
            if (auth) conn.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val headers = HashMap<String, String>()
            for ((k, v) in conn.headerFields) {
                if (k != null && v != null && v.isNotEmpty()) headers[k.lowercase(Locale.US)] = v[0]
            }
            return Resp(status, text, headers)
        } catch (e: SocketTimeoutException) {
            throw ORException(ErrKind.NETWORK, Friendly.TIMEOUT, "timeout")
        } catch (e: UnknownHostException) {
            throw ORException(ErrKind.NETWORK, Friendly.NETWORK, "offline")
        } catch (e: IOException) {
            throw ORException(ErrKind.NETWORK, Friendly.NETWORK, e.toString())
        } finally {
            conn.disconnect()
        }
    }

    private fun errorText(raw: String): String = try {
        val d = JSONObject(raw)
        val err = d.opt("error")
        if (err is JSONObject) {
            var msg = err.optString("message")
            val meta = err.optJSONObject("metadata")
            val r = meta?.optString("raw").orEmpty()
            if (r.isNotEmpty()) msg += " | " + r.take(300)
            msg
        } else err?.toString() ?: raw.take(300)
    } catch (e: Exception) {
        raw.take(300)
    }

    fun classify(status: Int, raw: String): ORException {
        val text = errorText(raw)
        val low = text.lowercase(Locale.US)
        return when {
            status == 401 -> ORException(ErrKind.AUTH, Friendly.AUTH, text)
            status == 402 -> ORException(ErrKind.CREDITS, Friendly.CREDITS, text)
            status == 403 -> ORException(ErrKind.MODERATION, Friendly.MODERATION, text)
            status == 429 ->
                if ("per-day" in low || "per day" in low || "daily" in low)
                    ORException(ErrKind.QUOTA, Friendly.QUOTA, text)
                else ORException(ErrKind.RATE, Friendly.RATE, text)
            status in listOf(400, 404, 410, 422) ->
                if ("context" in low && ("length" in low || "too long" in low))
                    ORException(ErrKind.CONTENT, "The story got too long for that model.", text)
                else ORException(ErrKind.MODEL, Friendly.MODEL, text)
            status == 408 -> ORException(ErrKind.NETWORK, Friendly.TIMEOUT, text)
            status >= 500 -> ORException(ErrKind.SERVER, Friendly.SERVER, text)
            else -> ORException(ErrKind.UNKNOWN, Friendly.UNKNOWN, "HTTP $status $text")
        }
    }

    /** GET /key — checks the key without spending a completion call. */
    fun checkKey(): JSONObject {
        if (apiKey.isBlank()) throw ORException(ErrKind.AUTH, "No API key set yet.")
        val r = request("GET", "/key", null, true, 25_000)
        if (r.status != 200) throw classify(r.status, r.body)
        return try {
            JSONObject(r.body).optJSONObject("data") ?: JSONObject()
        } catch (e: Exception) {
            throw ORException(ErrKind.UNKNOWN, "Unexpected reply from OpenRouter.", r.body.take(200))
        }
    }

    /** Ranked list of free text models, blocklist removed. */
    fun listFreeModels(): List<String> {
        val r = request("GET", "/models", null, false, 30_000)
        if (r.status != 200) throw classify(r.status, r.body)
        val items = try {
            JSONObject(r.body).getJSONArray("data")
        } catch (e: Exception) {
            throw ORException(ErrKind.UNKNOWN, "Couldn't read the model list.", r.body.take(200))
        }
        val found = LinkedHashMap<String, Int>()
        for (i in 0 until items.length()) {
            val m = items.optJSONObject(i) ?: continue
            val id = m.optString("id")
            if (id.isEmpty()) continue
            val pricing = m.optJSONObject("pricing")
            val p = pricing?.optString("prompt", "1") ?: "1"
            val c = pricing?.optString("completion", "1") ?: "1"
            val free = id.endsWith(":free") || ((p == "0" || p == "0.0") && (c == "0" || c == "0.0"))
            if (!free) continue
            val low = id.lowercase(Locale.US)
            if (BLOCKLIST.any { it in low }) continue
            val outs = m.optJSONObject("architecture")?.optJSONArray("output_modalities")
            if (outs != null) {
                var text = false
                for (j in 0 until outs.length()) if (outs.optString(j) == "text") text = true
                if (!text) continue
            }
            val ctx = m.optInt("context_length", 0)
            if (ctx in 1..7999) continue
            found[id] = ctx
        }
        return rankModels(found)
    }

    /**
     * Sends a chat request, falling back through [chain].
     * Returns (text, modelUsed). Throws ORException. Call from Dispatchers.IO.
     */
    suspend fun chat(
        messages: JSONArray,
        chain: List<String>,
        maxTokens: Int = 1000,
        temperature: Double = 0.9,
        onStatus: ((String) -> Unit)? = null,
        maxModels: Int = 4,
        maxAttempts: Int = 6,
    ): Pair<String, String> {
        if (apiKey.isBlank()) throw ORException(ErrKind.AUTH, "Add your OpenRouter API key in Settings first.")
        val clean = chain.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) throw ORException(ErrKind.MODEL, "No models configured. Open Settings and tap Refresh models.")

        val now = System.currentTimeMillis()
        var usable = clean.filter {
            (deadModels[it] ?: 0L) < now - 30 * 60_000 && (cooldown[it] ?: 0L) < now
        }
        if (usable.isEmpty()) usable = clean
        usable = usable.take(maxModels)

        var attempts = 0
        var rateHits = 0
        var lastErr: ORException? = null

        for ((i, model) in usable.withIndex()) {
            var t = 0
            modelLoop@ while (t < 2) {
                t++
                currentCoroutineContext().ensureActive()
                if (attempts >= maxAttempts) break@modelLoop
                usage.check()
                attempts++
                val body = JSONObject()
                    .put("model", model)
                    .put("messages", messages)
                    .put("max_tokens", maxTokens)
                    .put("temperature", temperature)
                    .toString()
                val resp: Resp
                try {
                    resp = request("POST", "/chat/completions", body, true, 75_000)
                } catch (e: ORException) {
                    usage.add()
                    lastErr = e
                    onStatus?.invoke("Connection trouble... retrying")
                    if (e.detail == "timeout") break@modelLoop
                    delay(1500)
                    continue@modelLoop
                }
                usage.add()

                if (resp.status == 200) {
                    val (text, err) = extract(resp.body)
                    if (err == null && text != null) return text to model
                    lastErr = err
                    if (err?.kind == ErrKind.RATE) cooldown[model] = System.currentTimeMillis() + 60_000
                    break@modelLoop
                }

                val err = classify(resp.status, resp.body)
                lastErr = err
                if (err.kind == ErrKind.QUOTA) usage.markExhausted()
                if (err.fatal || err.kind == ErrKind.MODERATION) throw err
                when (err.kind) {
                    ErrKind.MODEL -> {
                        deadModels[model] = System.currentTimeMillis()
                        break@modelLoop
                    }
                    ErrKind.RATE -> {
                        rateHits++
                        cooldown[model] = System.currentTimeMillis() + 60_000
                        val wait = retryAfter(resp.headers)
                        if (rateHits >= 2 && wait != null && wait <= 20) {
                            onStatus?.invoke("Free models are busy... waiting ${wait}s")
                            delay(wait * 1000L)
                        }
                        break@modelLoop
                    }
                    ErrKind.SERVER, ErrKind.CONTENT -> break@modelLoop
                    else -> delay(1000)
                }
            }
            if (i + 1 < usable.size) onStatus?.invoke("A voice faltered... another takes up the pen")
        }
        throw lastErr ?: ORException(ErrKind.MODEL, Friendly.MODEL)
    }

    private fun retryAfter(h: Map<String, String>): Int? = try {
        when {
            h["retry-after"] != null -> maxOf(1, h["retry-after"]!!.toDouble().toInt())
            h["x-ratelimit-reset"] != null -> {
                val wait = ((h["x-ratelimit-reset"]!!.toDouble() - System.currentTimeMillis()) / 1000).toInt()
                if (wait < 120) maxOf(1, wait) else null
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** OpenRouter can embed errors inside 200 replies. */
    private fun extract(raw: String): Pair<String?, ORException?> {
        val d = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return null to ORException(ErrKind.CONTENT, Friendly.CONTENT, raw.take(200))
        }
        val err = d.opt("error")
        if (err != null && err != JSONObject.NULL) {
            val code = (err as? JSONObject)?.optInt("code", 500) ?: 500
            return null to classify(code, raw)
        }
        return try {
            val choice = d.getJSONArray("choices").getJSONObject(0)
            if (choice.has("error") && !choice.isNull("error")) {
                return null to ORException(ErrKind.SERVER, Friendly.SERVER, choice.opt("error").toString().take(200))
            }
            val msg = choice.optJSONObject("message")
            val content = msg?.opt("content")
            val text = when (content) {
                is String -> content
                is JSONArray -> buildString {
                    for (j in 0 until content.length()) append(content.optJSONObject(j)?.optString("text").orEmpty())
                }
                else -> ""
            }.trim()
            if (text.isEmpty()) null to ORException(ErrKind.CONTENT, Friendly.CONTENT, "empty reply")
            else text to null
        } catch (e: Exception) {
            null to ORException(ErrKind.CONTENT, Friendly.CONTENT, raw.take(200))
        }
    }
}

fun rankModels(ctx: Map<String, Int>): List<String> {
    fun score(id: String): Int {
        val low = id.lowercase(Locale.US)
        val i = PREFERENCE.indexOfFirst { it in low }
        return if (i == -1) PREFERENCE.size else i
    }
    return ctx.keys.sortedWith(compareBy<String>({ score(it) }, { -(ctx[it] ?: 0) }))
}

fun family(id: String): String = id.substringBefore("/")

/** Gives the three voices models from three different families. */
fun assignRoles(models: List<String>): MutableMap<String, String> {
    val roles = mutableMapOf<String, String>()
    val used = mutableSetOf<String>()
    for (role in listOf("narrator", "editor", "archivist")) {
        val pick = models.firstOrNull { family(it) !in used } ?: models.firstOrNull() ?: ""
        roles[role] = pick
        used.add(family(pick))
    }
    return roles
}
