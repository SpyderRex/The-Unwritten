package com.spyderrex.unwritten.game

import com.spyderrex.unwritten.data.ErrKind
import com.spyderrex.unwritten.data.ORException
import com.spyderrex.unwritten.data.OpenRouterClient
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt
import kotlin.random.Random

private const val RECENT_TURNS = 6
private const val COMPRESS_EVERY = 6

class GameRuleException(message: String) : Exception(message)

data class TurnResult(val pageFound: Boolean = false, val editor: Boolean = false, val ended: Boolean = false)

/**
 * The rules of THE UNWRITTEN. All public functions that talk to the
 * network are suspend functions meant for Dispatchers.IO. The state only
 * changes once the Narrator has answered successfully.
 */
class Engine(private val client: OpenRouterClient, private val saveFile: File) {

    var roles: Map<String, String> = emptyMap()
    var allModels: List<String> = emptyList()
    var state: GameState? = null
    private val rng = Random(System.nanoTime())

    // ------------------------------------------------------------ chains
    fun chain(role: String): List<String> {
        val order = when (role) {
            "narrator" -> listOf("narrator", "archivist", "editor")
            "editor" -> listOf("editor", "narrator", "archivist")
            else -> listOf("archivist", "narrator", "editor")
        }
        return (order.map { roles[it].orEmpty() } + allModels).filter { it.isNotBlank() }.distinct()
    }

    // ------------------------------------------------------------ saves
    private val backupFile get() = File(saveFile.path + ".bak")

    fun hasActiveSave(): Boolean = try {
        saveFile.exists() && !JSONObject(saveFile.readText()).optBoolean("game_over")
    } catch (e: Exception) {
        false
    }

    fun save() {
        val s = state ?: return
        val tmp = File(saveFile.path + ".tmp")
        tmp.writeText(s.toJson().toString())
        if (!tmp.renameTo(saveFile)) {
            saveFile.writeText(tmp.readText()); tmp.delete()
        }
    }

    fun load(): Boolean {
        for (f in listOf(saveFile, backupFile)) {
            try {
                val s = GameState.fromJson(JSONObject(f.readText()))
                if (s != null) {
                    state = s; return true
                }
            } catch (_: Exception) {
            }
        }
        return false
    }

    private fun backup() {
        try {
            if (saveFile.exists()) saveFile.copyTo(backupFile, overwrite = true)
        } catch (_: Exception) {
        }
    }

    fun deleteSave() {
        saveFile.delete(); backupFile.delete()
    }

    // ------------------------------------------------------------ new game
    fun newState(name: String, originKey: String) {
        val o = originFor(originKey)
        val n = name.trim().take(40).ifEmpty { "Nobody" }
        state = GameState(
            name = n, origin = o.key, ink = o.ink, coherence = o.coherence, lore = o.lore,
            inventory = o.items.toMutableList(),
        ).also { it.log.add(LogEntry("system", "Chapter One. $n wakes inside the book.")) }
    }

    // ------------------------------------------------------------ prompts
    private fun statusBlock(): String {
        val s = state!!
        val inv = if (s.inventory.isEmpty()) "nothing" else s.inventory.joinToString(", ")
        return "CURRENT STATE - turn ${s.turn + 1}, location: ${s.location.ifEmpty { "unknown" }}, " +
            "ink ${s.ink}/$MAX_INK, coherence ${s.coherence}/$MAX_COHERENCE, lore ${s.lore}, " +
            "lost pages ${s.pages}/7, carrying: $inv."
    }

    private fun msg(role: String, content: String) = JSONObject().put("role", role).put("content", content)

    private fun narratorMessages(action: String, rewrite: Boolean): JSONArray {
        val s = state!!
        val o = originFor(s.origin)
        val finale = s.pages >= PAGES_TO_WIN
        val words = if (finale) "220-320" else "130-210"
        val system = Prompts.NARRATOR.fill(
            "name" to s.name, "origin" to o.title, "words" to words, "max_ink" to MAX_INK,
            "max_coh" to MAX_COHERENCE, "pages" to s.pages,
        )
        val list = mutableListOf<Pair<String, String>>()
        list.add("system" to system)
        var memory = "PREMISE: ${o.premise}"
        if (s.summary.isNotEmpty()) memory += "\n\nSTORY SO FAR: ${s.summary}"
        list.add("user" to memory)
        list.add("assistant" to """{"scene": "(The Narrator remembers.)", "choices": []}""")
        for (h in s.history.takeLast(RECENT_TURNS * 3)) {
            when (h.who) {
                "narrator" -> list.add("assistant" to JSONObject().put("scene", h.text).toString())
                "editor" -> list.add("user" to "[THE EDITOR'S REVISION, now true: ${h.text}]")
                else -> list.add("user" to "PLAYER: ${h.text}")
            }
        }
        val act = when {
            action == BEGIN -> "Open the story. Turn 1: describe ${s.name} waking and realising they are in a book. " +
                "Introduce one intriguing character and hint that Lost Pages exist."
            rewrite -> "PLAYER USES A REWRITE (spent $REWRITE_COST Ink to edit reality): \"$action\". Make it true."
            else -> "PLAYER ACTION: $action"
        }
        var tail = statusBlock() + "\n" + act
        if (finale) tail += "\n" + Prompts.FINALE.fill("name" to s.name, "words" to words)
        tail += "\nReply with the JSON object only."
        list.add("user" to tail)

        // merge consecutive user messages (some providers reject them)
        val merged = mutableListOf<Pair<String, String>>()
        for (m in list) {
            if (merged.isNotEmpty() && merged.last().first == "user" && m.first == "user") {
                merged[merged.size - 1] = "user" to (merged.last().second + "\n" + m.second)
            } else merged.add(m)
        }
        return JSONArray().apply { merged.forEach { put(msg(it.first, it.second)) } }
    }

    // ------------------------------------------------------------ turn
    suspend fun takeTurn(actionIn: String, rewrite: Boolean, onStatus: (String) -> Unit): TurnResult {
        val s = state ?: throw GameRuleException("No story in progress.")
        if (s.gameOver) throw GameRuleException("This story has ended. Start a new one.")
        if (s.pendingRevision != null) throw GameRuleException("The Editor's revision is waiting. Accept it or strike it out.")
        val action = actionIn.trim().take(400)
        if (action.isEmpty()) throw GameRuleException("Type an action or tap a choice.")
        if (rewrite && s.ink < REWRITE_COST + 1)
            throw GameRuleException("A Rewrite costs $REWRITE_COST Ink, and you can't spend your last drop.")

        val msgs = narratorMessages(action, rewrite)
        var chain = chain("narrator")
        var data: JSONObject? = null
        var model = ""
        for (attempt in 0 until 2) {
            val (text, m) = client.chat(msgs, chain, maxTokens = 1400, temperature = 0.95, onStatus = onStatus)
            model = m
            data = parseScene(text)
            if (data != null) break
            chain = chain.filter { it != m }
            onStatus("The Narrator's page smudged... another voice tries")
            if (chain.isEmpty()) break
        }
        if (data == null) throw ORException(ErrKind.CONTENT, "The Narrator's reply was garbled. Try again.")

        // ---- from here on the state changes
        backup()
        val finale = s.pages >= PAGES_TO_WIN
        var pageFound = false
        if (action != BEGIN) {
            val label = (if (rewrite) "REWRITE: " else "") + action
            s.log.add(LogEntry("player", label))
            s.history.add(HistoryEntry("player", label))
        }
        if (rewrite) s.ink -= REWRITE_COST

        val scene = data.optString("scene").trim().take(3500)
        s.log.add(LogEntry("narration", scene))
        s.history.add(HistoryEntry("narrator", scene))
        s.modelsUsed["narrator"] = model

        val dInk = clampInt(data.opt("ink"), -3, 3)
        val dCoh = clampInt(data.opt("coherence"), -2, 1)
        val dLore = clampInt(data.opt("lore"), 0, 5)
        s.ink = (s.ink + dInk).coerceIn(0, MAX_INK)
        s.coherence = (s.coherence + dCoh).coerceIn(0, MAX_COHERENCE)
        s.lore += dLore
        val changes = mutableListOf<String>()
        if (dInk != 0) changes.add("Ink %+d".format(dInk))
        if (dCoh != 0) changes.add("Coherence %+d".format(dCoh))
        if (dLore != 0) changes.add("Lore +$dLore")

        if (truthy(data.opt("page_found")) && s.turn >= 1 && !finale) {
            s.pages = (s.pages + 1).coerceAtMost(PAGES_TO_WIN)
            changes.add("LOST PAGE FOUND (${s.pages}/7)")
            pageFound = true
        }
        for (it in strList(data.opt("lose_items"))) {
            val match = s.inventory.firstOrNull { x ->
                x.equals(it, true) || x.contains(it, true)
            }
            if (match != null) {
                s.inventory.remove(match); changes.add("Lost: $match")
            }
        }
        for (it in strList(data.opt("gain_items"))) {
            if (s.inventory.none { x -> x.equals(it, true) } && s.inventory.size < 12) {
                s.inventory.add(it); changes.add("Gained: $it")
            }
        }
        val loc = data.optString("location").trim()
        if (loc.isNotEmpty() && loc != "null") s.location = loc.take(60)
        if (changes.isNotEmpty()) s.log.add(LogEntry("system", changes.joinToString("  |  ")))

        val choices = strList(data.opt("choices"), 3, 90)
        s.turn += 1

        // ---- endings
        val endingTitle = data.optString("ending").trim().let { if (it == "null") "" else it }
        if (finale) {
            s.gameOver = true
            s.fate = "won"
            s.ending = endingTitle.take(80).ifEmpty { "The Unwritten, Written" }
            s.log.add(LogEntry("system", "THE END: ${s.ending}"))
            s.choices = emptyList()
            save()
            return TurnResult(pageFound, ended = true)
        }
        if (s.pages >= PAGES_TO_WIN) {
            s.log.add(LogEntry("system", "All seven Lost Pages are yours. The final chapter waits for your next move."))
        }
        if (s.ink <= 0 || s.coherence <= 0) {
            endBadly(if (s.ink <= 0) "faded" else "unraveled", onStatus)
            save()
            return TurnResult(pageFound, ended = true)
        }
        s.choices = if (choices.size >= 2) choices else Prompts.GENERIC_CHOICES

        // ---- the Editor strikes? (never blocks the turn)
        var editor = false
        if (editorDue()) {
            try {
                val rev = editorRevision(onStatus)
                if (rev != null) {
                    s.pendingRevision = rev
                    s.lastEditorTurn = s.turn
                    editor = true
                }
            } catch (e: CancellationException) {
                save(); throw e
            } catch (_: Exception) {
            }
        }

        // ---- the Archivist files memories (never blocks the turn)
        if (s.turn - s.lastCompressTurn >= COMPRESS_EVERY && s.history.size > RECENT_TURNS * 2) {
            try {
                compress(onStatus)
            } catch (e: CancellationException) {
                save(); throw e
            }
        }
        save()
        return TurnResult(pageFound, editor, false)
    }

    private fun parseScene(text: String): JSONObject? {
        val d = extractJson(text)
        if (d != null) {
            for (k in listOf("scene", "narration", "story", "text", "content")) {
                val v = d.opt(k)
                if (v is String && v.trim().length >= 40) {
                    d.put("scene", v); return d
                }
            }
            return null
        }
        val prose = stripThink(text).trim()
        if ('{' in prose || prose.length < 80) return null
        return JSONObject().put("scene", prose.take(2500)).put("choices", JSONArray())
    }

    private fun editorDue(): Boolean {
        val s = state!!
        if (s.turn < 2 || s.pages >= PAGES_TO_WIN) return false
        if (client.usage.remaining < 3) return false
        val gap = s.turn - s.lastEditorTurn
        if (gap < 3) return false
        val chance = minOf(0.8, 0.35 + 0.1 * (gap - 3))
        return rng.nextDouble() < chance
    }

    private fun recentText(n: Int): String = state!!.history.takeLast(n).joinToString("\n") {
        val who = when (it.who) {
            "player" -> "PLAYER"; "narrator" -> "NARRATOR"; else -> "EDITOR'S REVISION"
        }
        "$who: ${it.text}"
    }

    private suspend fun editorRevision(onStatus: (String) -> Unit): Revision? {
        val s = state!!
        onStatus("Red ink is bleeding into the margin...")
        val msgs = JSONArray()
            .put(msg("system", Prompts.EDITOR.fill("name" to s.name)))
            .put(msg("user", statusBlock() + "\n\nWHAT JUST HAPPENED:\n" + recentText(4) +
                "\n\nWrite your margin note and revision. JSON only."))
        val (text, model) = client.chat(msgs, chain("editor"), maxTokens = 500, temperature = 1.0,
            maxModels = 2, maxAttempts = 2)
        val d = extractJson(text) ?: return null
        val note = d.optString("note").trim()
        if (note.isEmpty() || note == "null") return null
        s.modelsUsed["editor"] = model
        val lose = d.optString("lose_item").trim().let { if (it == "null") "" else it }
        val match = if (lose.isEmpty()) null else
            s.inventory.firstOrNull { it.equals(lose, true) || it.contains(lose, true) }
        val revision = d.optString("revision").trim().let { if (it.isEmpty() || it == "null") "" else it }
        return Revision(
            note = note.take(600),
            revision = revision.take(300).ifEmpty { "Something small and important is no longer where you left it." },
            loseItem = match ?: "",
            coherence = clampInt(d.opt("coherence"), -2, 0, -1),
        )
    }

    /** Accept: the revision becomes true. Strike: spend Ink to cross it out. No API call. */
    suspend fun resolveRevision(accept: Boolean, onStatus: (String) -> Unit) {
        val s = state ?: return
        val rev = s.pendingRevision ?: return
        if (!accept) {
            if (s.ink < STRIKE_COST + 1)
                throw GameRuleException("Striking it out costs $STRIKE_COST Ink. You don't have enough.")
            s.ink -= STRIKE_COST
            s.log.add(LogEntry("system", "You strike the Editor's words through. Ink -$STRIKE_COST. The page holds."))
            s.history.add(HistoryEntry("editor", "(The Editor tried to revise reality, but ${s.name} struck it out. " +
                "Nothing changed, and the Editor is furious.)"))
        } else {
            val changes = mutableListOf<String>()
            s.coherence = (s.coherence + rev.coherence).coerceAtLeast(0)
            if (rev.coherence != 0) changes.add("Coherence ${rev.coherence}")
            if (rev.loseItem.isNotEmpty() && s.inventory.remove(rev.loseItem)) changes.add("Lost: ${rev.loseItem}")
            s.lore += 1
            changes.add("Lore +1")
            s.log.add(LogEntry("system", "The revision stands: ${rev.revision}  (${changes.joinToString("  |  ")})"))
            s.history.add(HistoryEntry("editor", rev.revision))
        }
        s.pendingRevision = null
        if (s.coherence <= 0 || s.ink <= 0) endBadly(if (s.ink <= 0) "faded" else "unraveled", onStatus)
        save()
    }

    private suspend fun compress(onStatus: (String) -> Unit) {
        val s = state!!
        val keep = RECENT_TURNS * 2
        val old = s.history.dropLast(keep)
        if (old.isEmpty()) return
        onStatus("The Archivist files away old chapters...")
        val textOld = old.joinToString("\n") { "${it.who.uppercase()}: ${it.text}" }.takeLast(9000)
        try {
            val (text, model) = client.chat(
                JSONArray()
                    .put(msg("system", Prompts.ARCHIVIST_SUMMARY))
                    .put(msg("user", "EARLIER MEMORY: ${s.summary.ifEmpty { "(none)" }}\n\nNEW EVENTS TO FOLD IN:\n$textOld")),
                chain("archivist"), maxTokens = 500, temperature = 0.4, maxModels = 2, maxAttempts = 2,
            )
            val summary = stripThink(text).trim()
            if (summary.length > 40) {
                s.summary = summary.take(1600)
                s.modelsUsed["archivist"] = model
                trimHistory(keep)
                return
            }
        } catch (e: ORException) {
            // fall through to the crude memory below
        }
        val crude = old.filter { it.who != "player" }.joinToString(" ") { it.text.take(160) }
        s.summary = (s.summary + " " + crude).takeLast(1600).trim()
        trimHistory(keep)
    }

    private fun trimHistory(keep: Int) {
        val s = state!!
        val kept = s.history.takeLast(keep)
        s.history.clear(); s.history.addAll(kept)
        s.lastCompressTurn = s.turn
    }

    private suspend fun endBadly(fate: String, onStatus: (String) -> Unit) {
        val s = state!!
        s.gameOver = true
        s.fate = fate
        s.choices = emptyList()
        s.pendingRevision = null
        val title = if (fate == "faded") "Faded from the Page" else "The Story Unravels"
        s.ending = title
        var epilogue: String? = null
        if (client.usage.remaining >= 2) {
            try {
                onStatus("The Archivist is writing your epilogue...")
                val fateTxt = if (fate == "faded") "they ran out of Ink and faded from the page"
                else "their story lost all coherence and unravelled"
                val (text, _) = client.chat(
                    JSONArray()
                        .put(msg("system", Prompts.ARCHIVIST_EPILOGUE.fill("name" to s.name, "fate" to fateTxt)))
                        .put(msg("user", "STORY SO FAR: ${s.summary}\n\nFINAL MOMENTS:\n${recentText(6)}")),
                    chain("archivist"), maxTokens = 500, temperature = 0.8, maxModels = 2, maxAttempts = 2,
                )
                epilogue = stripThink(text).trim().takeIf { it.length >= 40 }
            } catch (e: ORException) {
                epilogue = null
            }
        }
        s.log.add(LogEntry(if (fate == "faded") "editor" else "system", epilogue ?: Prompts.STATIC_ENDINGS.getValue(fate)))
        s.log.add(LogEntry("system", "THE END: $title"))
    }

    fun scoreLine(): String {
        val s = state ?: return ""
        return "${s.ending.ifEmpty { "Unfinished" }}  |  ${s.turn} turns  |  ${s.pages}/7 pages  |  ${s.lore} lore"
    }

    companion object {
        const val BEGIN = "__BEGIN__"
    }
}

// ------------------------------------------------------------ JSON helpers
fun stripThink(t: String): String =
    t.replace(Regex("(?s)<think>.*?</think>", RegexOption.IGNORE_CASE), "")

/** Finds the first JSON object in a model reply, tolerating fences, chatter and small syntax slips. */
fun extractJson(text: String?): JSONObject? {
    if (text.isNullOrBlank()) return null
    var t = stripThink(text.trim()).trim()
    t = t.replace(Regex("^```(?:json)?", RegexOption.IGNORE_CASE), "").replace(Regex("```\\s*$"), "").trim()
    var start = t.indexOf('{')
    while (start != -1) {
        var depth = 0
        var inStr = false
        var esc = false
        var i = start
        var end = -1
        while (i < t.length) {
            val c = t[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else if (c == '"') inStr = true
            else if (c == '{') depth++
            else if (c == '}') {
                depth--
                if (depth == 0) {
                    end = i; break
                }
            }
            i++
        }
        if (end != -1) {
            val chunk = t.substring(start, end + 1)
            for (cand in listOf(chunk, repairJson(chunk))) {
                try {
                    return JSONObject(cand)
                } catch (_: Exception) {
                }
            }
        }
        start = t.indexOf('{', start + 1)
    }
    return null
}

private fun repairJson(s0: String): String {
    var s = s0.replace('\u201c', '"').replace('\u201d', '"')
    s = s.replace(Regex(",\\s*([}\\]])"), "$1")
    val out = StringBuilder()
    var inStr = false
    var esc = false
    for (c in s) {
        if (inStr) {
            if (esc) esc = false
            else if (c == '\\') esc = true
            else if (c == '"') inStr = false
            else if (c == '\n') {
                out.append("\\n"); continue
            }
        } else if (c == '"') inStr = true
        out.append(c)
    }
    return out.toString()
}

private fun clampInt(v: Any?, lo: Int, hi: Int, default: Int = 0): Int {
    val n = when (v) {
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull()
        else -> null
    } ?: return default
    return n.roundToInt().coerceIn(lo, hi)
}

private fun truthy(v: Any?): Boolean = when (v) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    is String -> v.trim().lowercase() in setOf("true", "yes", "1")
    else -> false
}

private fun strList(v: Any?, limit: Int = 4, maxLen: Int = 80): List<String> {
    val out = mutableListOf<String>()
    when (v) {
        is JSONArray -> for (i in 0 until v.length()) {
            val s = v.opt(i)?.toString()?.trim().orEmpty()
            if (s.isNotEmpty() && s != "null") out.add(s.take(maxLen))
        }
        is String -> if (v.isNotBlank() && v != "null") out.add(v.trim().take(maxLen))
    }
    return out.take(limit)
}
