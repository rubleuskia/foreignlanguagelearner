package com.rubleuskia.foreignlanguagelearner.data.model

/** The reading text of a legacy item: segments joined by blank lines, as `TranscriptDocument` on iOS. */
class TranscriptDocument(val segments: List<TranscriptSegment>) {
    val text: String = segments.joinToString(separator = "\n\n") { it.text }
}
