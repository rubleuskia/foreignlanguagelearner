package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.data.library.BookImportException
import com.rubleuskia.foreignlanguagelearner.data.model.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.BasicTranscriptParser
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.TranscriptParsing
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** Checks a `word-timings/<track>.json` file against its subtitles and audio before a package is accepted. */
interface WordTimingsValidating {
    @Throws(BookImportException::class)
    fun validate(timings: File, subtitles: File, audio: File, trackID: String, duration: Double)
}

/**
 * The schema, hash and monotonic-time checks of `WordAudioTimingFile.applying` without the token-by-token
 * comparison of the reader; a package that passes here is re-validated by the reader when it loads the chapter.
 * TODO(phase1): replace with the word-timings model from `core` once phase 1 lands.
 */
class BasicWordTimingsValidator(private val parser: TranscriptParsing = BasicTranscriptParser) : WordTimingsValidating {
    @Serializable
    private data class TimingFile(
        val schemaVersion: Int,
        val trackID: String,
        val audioSHA256: String,
        val textSHA256: String,
        val words: List<Word>,
    )

    @Serializable
    private data class Word(val text: String, val start: Double, val end: Double)

    private val json = Json { ignoreUnknownKeys = true }
    private val hex64 = Regex("^[0-9a-f]{64}$")

    @Suppress("ThrowsCount", "CyclomaticComplexMethod")
    override fun validate(timings: File, subtitles: File, audio: File, trackID: String, duration: Double) {
        val size = timings.length()
        if (!timings.isFile || size <= 0 || size > BookImportLimits.MAXIMUM_WORD_TIMINGS_BYTES) {
            throw BookImportException("Word timings must be nonempty JSON under 10 MB.")
        }
        val file = runCatching { json.decodeFromString<TimingFile>(timings.readText()) }.getOrNull()
            ?: throw BookImportException("Word timings do not match track $trackID and its subtitles.")
        val document: TranscriptDocument = parser.parse(subtitles.readText(), subtitles.extension)
        val tokens = Regex("\\S+").findAll(document.text).count()
        val normalized = BookTextNormalization.normalize(document.text)
        if (file.schemaVersion != 1 || file.trackID != trackID || !hex64.matches(file.audioSHA256) ||
            file.textSHA256 != BookTextNormalization.sha256(normalized) || file.words.isEmpty() ||
            file.words.size != tokens || !duration.isFinite() || duration <= 0
        ) {
            throw BookImportException("Word timings do not match track $trackID and its subtitles.")
        }
        var previousEnd = 0.0
        for (word in file.words) {
            if (!word.start.isFinite() || !word.end.isFinite() || word.start < 0 || word.end < word.start ||
                word.start + EPSILON < previousEnd || word.end > duration
            ) {
                throw BookImportException("Invalid word timing in track $trackID.")
            }
            previousEnd = word.end
        }
        if (file.audioSHA256 != audioHash(audio)) {
            throw BookImportException("Word timings do not match the audio for track $trackID.")
        }
    }

    private companion object {
        const val EPSILON = 0.000_001

        fun audioHash(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
