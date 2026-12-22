package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import com.rubleuskia.foreignlanguagelearner.data.model.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.data.model.TranscriptSegment

class TranscriptParseException(message: String) : Exception(message)

/** Parses SRT, WebVTT and TXT transcripts into segments, as `TranscriptParser.parse` on iOS. */
interface TranscriptParsing {
    fun parse(input: String, extension: String): TranscriptDocument
}

// TODO(phase1): replace with the core parser; this copy covers the import and vocabulary paths of phase 2.
object BasicTranscriptParser : TranscriptParsing {
    private val blankLine = Regex("\n[ \t]+\n")
    private val tags = Regex("<[^>]+>")

    @Suppress("ThrowsCount", "CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
    override fun parse(input: String, extension: String): TranscriptDocument {
        val text = input.replace(
            "\uFEFF",
            "",
        ).replace("\r\n", "\n").replace("\r", "\n").replace(blankLine, "\n\n").trim()
        if (text.isEmpty()) throw TranscriptParseException("The transcript is empty.")
        val ext = extension.lowercase()
        if (ext == "txt") return TranscriptDocument(listOf(TranscriptSegment(text = text)))
        if (ext != "srt" && ext != "vtt") throw TranscriptParseException("Choose an SRT, WebVTT, or TXT transcript.")
        val segments = mutableListOf<TranscriptSegment>()
        for (block in text.split("\n\n")) {
            val lines = block.split("\n")
            if (isHeaderBlock(lines.first())) continue
            val timing = lines.indexOfFirst { it.contains("-->") }
            if (timing < 0) {
                if (block.isBlank()) continue
                throw TranscriptParseException("A subtitle segment is missing timestamps.")
            }
            val times = lines[timing].split("-->")
            val start = times.getOrNull(0)?.trim()?.let(::timestamp)
            val end = times.getOrNull(1)?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.let(::timestamp)
            if (times.size != 2 || start == null || end == null || end <= start) {
                throw TranscriptParseException("A subtitle segment has invalid timestamps.")
            }
            val body = lines.drop(timing + 1).joinToString("\n").replace(tags, "")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("&nbsp;", " ").trim()
            if (body.isEmpty()) throw TranscriptParseException("A subtitle segment has no text.")
            segments += TranscriptSegment(start, end, body)
        }
        if (segments.isEmpty()) throw TranscriptParseException("No subtitle segments were found.")
        return TranscriptDocument(
            segments.withIndex().sortedWith(compareBy({ it.value.start }, { it.index })).map { it.value },
        )
    }

    private fun isHeaderBlock(first: String): Boolean =
        first == "WEBVTT" || first.startsWith("WEBVTT ") || first.startsWith("NOTE") || first == "STYLE" || first == "REGION"

    @Suppress("ReturnCount")
    fun timestamp(value: String): Double? {
        val parts = value.replace(",", ".").split(":")
        if (parts.size !in MINUTES_SECONDS..HOURS_MINUTES_SECONDS) return null
        val seconds = parts.last().toDoubleOrNull()?.takeIf {
            it.isFinite() && it >= 0 && it < SECONDS_PER_MINUTE
        } ?: return null
        val minutes = parts[parts.size - 2].toIntOrNull()?.takeIf { it in 0 until MINUTES_PER_HOUR } ?: return null
        val hours = if (parts.size == HOURS_MINUTES_SECONDS) parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null else 0
        return hours * SECONDS_PER_HOUR + minutes * SECONDS_PER_MINUTE + seconds
    }

    private const val MINUTES_SECONDS = 2
    private const val HOURS_MINUTES_SECONDS = 3
    private const val MINUTES_PER_HOUR = 60
    private const val SECONDS_PER_MINUTE = 60.0
    private const val SECONDS_PER_HOUR = 3600.0
}
