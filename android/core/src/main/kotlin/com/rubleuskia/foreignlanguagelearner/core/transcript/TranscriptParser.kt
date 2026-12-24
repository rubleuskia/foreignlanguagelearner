package com.rubleuskia.foreignlanguagelearner.core.transcript

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage

class TranscriptParseException(message: String) :
    Exception(message),
    LocalizableFailure {
    override val text = LocalizableMessage(message)
}

/** SRT, WebVTT and plain-text transcripts, parsed exactly as the iOS reader parses them. */
object TranscriptParser {
    private val blankLine = Regex("\n[ \t]+\n")
    private val markup = Regex("<[^>]+>")
    private const val SECONDS_PER_MINUTE = 60
    private const val SECONDS_PER_HOUR = 3600

    fun parse(input: String, extension: String): TranscriptDocument {
        val text = SwiftText.trimWhitespaceAndNewlines(
            input.replace("\uFEFF", "")
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .replace(blankLine, "\n\n"),
        )
        if (text.isEmpty()) throw TranscriptParseException("The transcript is empty.")
        val lowered = extension.lowercase()
        if (lowered == "txt") {
            return TranscriptDocument(segments = listOf(TranscriptSegment(start = null, end = null, text = text)))
        }
        if (lowered != "srt" && lowered != "vtt") {
            throw TranscriptParseException("Choose an SRT, WebVTT, or TXT transcript.")
        }
        val segments = mutableListOf<TranscriptSegment>()
        for (block in text.split("\n\n")) {
            val lines = block.split("\n")
            val first = lines.first()
            if (first == "WEBVTT" || first.startsWith("WEBVTT ") || first.startsWith("NOTE") || first == "STYLE" || first == "REGION") {
                continue
            }
            val timing = lines.indexOfFirst { it.contains("-->") }
            if (timing < 0) {
                if (SwiftText.trimWhitespaceAndNewlines(block).isEmpty()) continue
                throw TranscriptParseException("A subtitle segment is missing timestamps.")
            }
            val times = lines[timing].split("-->")
            val start = if (times.size == 2) timestamp(SwiftText.trimWhitespace(times[0])) else null
            val endToken = if (times.size == 2) SwiftText.splitOnWhitespace(times[1]).firstOrNull() else null
            val end = endToken?.let { timestamp(it) }
            if (start == null || end == null || end <= start) {
                throw TranscriptParseException("A subtitle segment has invalid timestamps.")
            }
            val body = SwiftText.trimWhitespaceAndNewlines(
                lines.drop(timing + 1).joinToString("\n")
                    .replace(markup, "")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&amp;", "&")
                    .replace("&nbsp;", " "),
            )
            if (body.isEmpty()) throw TranscriptParseException("A subtitle segment has no text.")
            segments.add(TranscriptSegment(start = start, end = end, text = body))
        }
        if (segments.isEmpty()) throw TranscriptParseException("No subtitle segments were found.")
        // sortedBy is stable: cues with equal starts keep their file order.
        return TranscriptDocument(segments = segments.sortedBy { it.start })
    }

    fun timestamp(value: String): Double? {
        val parts = value.replace(",", ".").split(":")
        if (parts.size != 2 && parts.size != 3) return null
        val seconds = SwiftText.parseDouble(parts.last()) ?: return null
        if (!seconds.isFinite() || seconds < 0 || seconds >= SECONDS_PER_MINUTE) return null
        val minutes = SwiftText.parseInt(parts[parts.size - 2]) ?: return null
        if (minutes < 0 || minutes >= SECONDS_PER_MINUTE) return null
        val hours = if (parts.size == 3) SwiftText.parseInt(parts[0]) ?: return null else 0
        if (hours < 0) return null
        return hours.toDouble() * SECONDS_PER_HOUR + minutes.toDouble() * SECONDS_PER_MINUTE + seconds
    }
}
