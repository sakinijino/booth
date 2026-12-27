package com.sakinijino.booth

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class Caption(
    val source: String = "",
    val translation: String = "",
    val sourceFinal: Boolean = false,
    val translationFinal: Boolean = false,
    val startMs: Long? = null,
    val endMs: Long? = null,
)

/** Recognition can run several sentences ahead of translation. Each stream owns its own cursor. */
internal class Transcript {
    private val rows = mutableListOf<Caption>()
    val entries: List<Caption> get() = rows
    private var original = 0
    private var translated = 0
    private var offset = 0L
    private var end = 0L

    fun reconnect() {
        original = rows.size
        translated = rows.size
        offset = end
    }

    fun append(source: Boolean, final: Boolean, text: String, startMs: Int, endMs: Int) {
        val index = if (source) original else translated
        if (index == rows.size) rows.add(Caption())
        val row = rows[index]
        var next = if (source) {
            row.copy(source = if (final) text.trim() else row.source + text, sourceFinal = final)
        } else {
            row.copy(translation = if (final) text.trim() else row.translation + text, translationFinal = final)
        }
        if (final) {
            if (source) original++ else translated++
            if (endMs > maxOf(0, startMs)) {
                next = next.copy(startMs = offset + maxOf(0, startMs), endMs = offset + endMs)
                end = maxOf(end, offset + endMs)
            }
        }
        rows[index] = next
    }

    fun export(format: String, bilingual: Boolean): String {
        val json = JSONArray()
        val lines = mutableListOf<String>()
        for (row in rows) {
            val source = row.source.takeIf { bilingual && row.sourceFinal && it.isNotBlank() }
            val translation = row.translation.takeIf { row.translationFinal && it.isNotBlank() }
            val text = listOfNotNull(source, translation).joinToString("\n")
            if (text.isEmpty()) continue
            when (format) {
                "json" -> json.put(JSONObject()
                    .put("start_ms", row.startMs).put("end_ms", row.endMs)
                    .put("source", source).put("translation", translation))
                "srt" -> {
                    val start = row.startMs ?: continue
                    val end = row.endMs ?: continue
                    lines.add("${lines.size + 1}\n${stamp(start)} --> ${stamp(end)}\n$text")
                }
                "txt" -> lines.add(text)
                else -> error("Unknown subtitle format")
            }
        }
        return when {
            json.length() > 0 -> json.toString(2)
            lines.isEmpty() -> ""
            else -> lines.joinToString("\n\n", postfix = "\n")
        }
    }

    private fun stamp(ms: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d",
        ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000)
}

internal data class DemoEvent(
    val time: Long, val source: Boolean, val final: Boolean, val text: String, val start: Int, val end: Int,
)

internal fun readDemo(lines: Sequence<String>): List<DemoEvent> = lines.mapNotNull { line ->
    val event = JSONObject(line)
    val name = event.getString("name")
    when (name) {
        "SourceSubtitleResponse", "SourceSubtitleEnd", "TranslationSubtitleResponse", "TranslationSubtitleEnd" ->
            DemoEvent(event.getLong("t_ms"), name.startsWith("Source"), name.endsWith("End"),
                event.getString("text"), event.optInt("start_ms"), event.optInt("end_ms"))
        else -> null
    }
}.toList()
