package com.spyderrex.unwritten.game

import org.json.JSONArray
import org.json.JSONObject

const val SAVE_VERSION = 1
const val PAGES_TO_WIN = 7
const val MAX_INK = 20
const val MAX_COHERENCE = 10
const val REWRITE_COST = 3
const val STRIKE_COST = 2

data class Origin(
    val key: String,
    val title: String,
    val blurb: String,
    val ink: Int,
    val coherence: Int,
    val lore: Int,
    val premise: String,
    val items: List<String>,
)

val ORIGINS = listOf(
    Origin(
        "margin", "The Margin-Born",
        "You were born in the margins of a discarded draft. You hold more Ink than anyone should.",
        15, 8, 0,
        "The protagonist was born from a doodle in the margin of a draft the authors threw away. " +
            "They wake in the crumpled paper city of Foolscap, where the streets are ruled lines and the rain smells of ink.",
        listOf("a quill that writes in your blood-colour", "a torn corner of a map"),
    ),
    Origin(
        "footnote", "The Footnote",
        "A minor character who read the index. You know too much, and the story knows you know.",
        11, 9, 5,
        "The protagonist was a footnote, a single line of small print, until they read the book's index and saw " +
            "how their story ends. They wake in the Lower Annotations, a cramped district of tiny buildings beneath the main text.",
        listOf("a magnifying lens", "a list of page numbers that should not exist"),
    ),
    Origin(
        "redacted", "The Redacted",
        "Your past is blacked out. Your mind is steady, but you remember almost nothing.",
        10, 10, 0,
        "The protagonist's entire backstory has been blacked out with heavy marker. They wake in the Censor's Archive, " +
            "a vault of shelves where forbidden sentences hum behind glass, with no memory of who they were.",
        listOf("a scrap of black tape", "a key with no teeth"),
    ),
)

fun originFor(key: String): Origin = ORIGINS.firstOrNull { it.key == key } ?: ORIGINS[0]

data class LogEntry(val kind: String, val text: String)       // narration, player, editor, system
data class HistoryEntry(val who: String, val text: String)    // player, narrator, editor
data class Revision(val note: String, val revision: String, val loseItem: String, val coherence: Int)

class GameState(
    var name: String,
    var origin: String,
    var turn: Int = 0,
    var ink: Int = 10,
    var coherence: Int = 10,
    var lore: Int = 0,
    var pages: Int = 0,
    val inventory: MutableList<String> = mutableListOf(),
    var location: String = "",
    var summary: String = "",
    val history: MutableList<HistoryEntry> = mutableListOf(),
    val log: MutableList<LogEntry> = mutableListOf(),
    var choices: List<String> = emptyList(),
    var pendingRevision: Revision? = null,
    var lastEditorTurn: Int = 0,
    var lastCompressTurn: Int = 0,
    var gameOver: Boolean = false,
    var ending: String = "",
    var fate: String = "",
    val modelsUsed: MutableMap<String, String> = mutableMapOf(),
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("version", SAVE_VERSION)
        o.put("name", name); o.put("origin", origin); o.put("turn", turn)
        o.put("ink", ink); o.put("coherence", coherence); o.put("lore", lore); o.put("pages", pages)
        o.put("inventory", JSONArray(inventory))
        o.put("location", location); o.put("summary", summary)
        o.put("history", JSONArray().apply {
            history.forEach { put(JSONObject().put("who", it.who).put("text", it.text)) }
        })
        o.put("log", JSONArray().apply {
            log.takeLast(400).forEach { put(JSONObject().put("kind", it.kind).put("text", it.text)) }
        })
        o.put("choices", JSONArray(choices))
        pendingRevision?.let {
            o.put("pending_revision", JSONObject().put("note", it.note).put("revision", it.revision)
                .put("lose_item", it.loseItem).put("coherence", it.coherence))
        }
        o.put("last_editor_turn", lastEditorTurn); o.put("last_compress_turn", lastCompressTurn)
        o.put("game_over", gameOver); o.put("ending", ending); o.put("fate", fate)
        o.put("models_used", JSONObject(modelsUsed as Map<*, *>))
        return o
    }

    fun copy(): GameState = fromJson(toJson())!!

    companion object {
        fun fromJson(o: JSONObject): GameState? {
            if (o.optInt("version", -1) != SAVE_VERSION) return null
            fun strings(a: JSONArray?): MutableList<String> {
                val l = mutableListOf<String>()
                if (a != null) for (i in 0 until a.length()) l.add(a.optString(i))
                return l
            }
            val s = GameState(
                name = o.optString("name", "Nobody"),
                origin = o.optString("origin", "margin"),
                turn = o.optInt("turn"),
                ink = o.optInt("ink", 10),
                coherence = o.optInt("coherence", 10),
                lore = o.optInt("lore"),
                pages = o.optInt("pages"),
                inventory = strings(o.optJSONArray("inventory")),
                location = o.optString("location"),
                summary = o.optString("summary"),
                choices = strings(o.optJSONArray("choices")),
                lastEditorTurn = o.optInt("last_editor_turn"),
                lastCompressTurn = o.optInt("last_compress_turn"),
                gameOver = o.optBoolean("game_over"),
                ending = o.optString("ending"),
                fate = o.optString("fate"),
            )
            o.optJSONArray("history")?.let { a ->
                for (i in 0 until a.length()) a.optJSONObject(i)?.let {
                    s.history.add(HistoryEntry(it.optString("who"), it.optString("text")))
                }
            }
            o.optJSONArray("log")?.let { a ->
                for (i in 0 until a.length()) a.optJSONObject(i)?.let {
                    s.log.add(LogEntry(it.optString("kind"), it.optString("text")))
                }
            }
            o.optJSONObject("pending_revision")?.let {
                s.pendingRevision = Revision(it.optString("note"), it.optString("revision"),
                    it.optString("lose_item"), it.optInt("coherence", -1))
            }
            o.optJSONObject("models_used")?.let { m ->
                for (k in m.keys()) s.modelsUsed[k] = m.optString(k)
            }
            return s
        }
    }
}
