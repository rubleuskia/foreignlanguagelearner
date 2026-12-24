package com.rubleuskia.foreignlanguagelearner.core.audio

import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptWordTiming
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/** The word-timing sidecar of a track (`docs/WORD_AUDIO_TIMINGS.md`): one entry per `\S+` token of the subtitles. */
@Serializable
data class WordAudioTimingFile(
    val schemaVersion: Int,
    val trackID: String,
    val audioSHA256: String,
    val textSHA256: String,
    val words: List<Word>,
) {
    @Serializable
    data class Word(val text: String, val start: Double, val end: Double)

    fun applying(document: TranscriptDocument, trackID: String, duration: Double): TranscriptDocument {
        val normalized = BookTextNormalization.normalize(document.text)
        val tokens = tokenExpression.findAll(
            document.text,
        ).map { Utf16Range(it.range.first, it.range.last - it.range.first + 1) }.toList()
        if (schemaVersion != 1 || this.trackID != trackID || !audioHashPattern.matches(audioSHA256) ||
            textSHA256 != BookTextNormalization.sha256(normalized) || words.isEmpty() || words.size != tokens.size ||
            !duration.isFinite() || duration <= 0
        ) {
            throw BookManifestException(
                LocalizableMessage("Word timings do not match track %@ and its subtitles.", trackID),
            )
        }
        var previousEnd = 0.0
        val timings = words.zip(tokens).map { (word, token) ->
            val end = DecodedDuration.clamped(word.end, duration)
            if (SwiftText.nfc(word.text) != SwiftText.nfc(token.substring(document.text)) ||
                !word.start.isFinite() || !word.end.isFinite() || word.start < 0 ||
                word.end < word.start || word.start + MONOTONIC_TOLERANCE < previousEnd || end == null
            ) {
                throw BookManifestException(LocalizableMessage("Invalid word timing in track %@.", trackID))
            }
            previousEnd = word.end
            TranscriptWordTiming(
                range = token,
                start = minOf(word.start, end),
                end = end,
                isSpoken = SwiftText.containsAlphanumeric(word.text),
            )
        }
        return TranscriptDocument(
            segments = document.segments,
            sourceIndices = document.sourceIndices,
            wordTimings = timings,
        )
    }

    companion object {
        const val MAXIMUM_BYTES = 10_000_000
        const val MAXIMUM_COMBINED_BYTES = 50_000_000
        private const val MONOTONIC_TOLERANCE = 0.000_001
        private val tokenExpression = Regex("[^\\p{IsWhite_Space}]+")
        private val audioHashPattern = Regex("[0-9a-f]{64}")

        /** `read(url)` without the file: the bytes must be nonempty JSON under 10 MB. */
        fun decode(data: ByteArray): WordAudioTimingFile {
            if (data.isEmpty() || data.size > MAXIMUM_BYTES) {
                throw BookManifestException("Word timings must be nonempty JSON under 10 MB.")
            }
            return try {
                SwiftJson.decode(serializer(), data)
            } catch (error: SerializationException) {
                throw BookManifestException(
                    LocalizableMessage("Word timings are not valid JSON: %@", error.message.orEmpty()),
                    error,
                )
            } catch (error: IllegalArgumentException) {
                throw BookManifestException(
                    LocalizableMessage("Word timings are not valid JSON: %@", error.message.orEmpty()),
                    error,
                )
            }
        }
    }
}
