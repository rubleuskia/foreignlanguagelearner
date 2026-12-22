package com.rubleuskia.foreignlanguagelearner.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

// The JSON column models of a learning item. Field names and defaults copy App/Models/LibraryModels.swift.
// TODO(phase1): move to core when the shared library-backup models land there.

@Serializable
data class TranscriptSegment(
    val start: Double? = null,
    val end: Double? = null,
    val text: String,
)

@Serializable
data class LearningPart(
    @Serializable(with = UuidSerializer::class) val id: UUID = UUID.randomUUID(),
    val start: Double,
    val end: Double,
    val isCompleted: Boolean = false,
    val lastPosition: Double = start,
)

@Serializable
enum class TrackAlignmentStatus {
    @SerialName("aligned")
    ALIGNED,

    @SerialName("review-required")
    REVIEW_REQUIRED,

    @SerialName("untimed")
    UNTIMED,
    ;

    val hasTimedTranscript: Boolean get() = this != UNTIMED
}

@Serializable
data class LearningTrack(
    val id: String,
    val title: String,
    val mediaFilename: String,
    val subtitleFilename: String? = null,
    val wordTimingsFilename: String? = null,
    val duration: Double,
    val alignmentStatus: TrackAlignmentStatus = TrackAlignmentStatus.UNTIMED,
    val lastPosition: Double = 0.0,
    val isCompleted: Boolean = false,
)

enum class BookSynchronizationState {
    SYNCED,
    REVIEW_REQUIRED,
    PARTLY_SYNCED,
    PARTLY_SYNCED_REVIEW,
    UNTIMED,
    ;

    companion object {
        fun resolve(tracks: List<LearningTrack>): BookSynchronizationState {
            val timed = tracks.filter { it.alignmentStatus.hasTimedTranscript }
            val review = timed.any { it.alignmentStatus == TrackAlignmentStatus.REVIEW_REQUIRED }
            return when {
                timed.isEmpty() -> UNTIMED
                timed.size == tracks.size && review -> REVIEW_REQUIRED
                timed.size == tracks.size -> SYNCED
                review -> PARTLY_SYNCED_REVIEW
                else -> PARTLY_SYNCED
            }
        }
    }
}

@Serializable
data class WordHelpItem(
    val sourceText: String,
    val translationText: String,
    val isGrammarWord: Boolean = false,
    val polishDictionaryResult: String? = null,
)

enum class TranslationStatus(val raw: String) {
    PENDING("pending"),
    TRANSLATING("translating"),
    NEEDS_DOWNLOAD("needsDownload"),
    READY("ready"),
    FAILED("failed"),
    UNSUPPORTED("unsupported"),
    ;

    companion object {
        fun fromRaw(raw: String): TranslationStatus = entries.firstOrNull { it.raw == raw } ?: PENDING
    }
}

enum class TranslationOrigin(val raw: String) {
    APPLE("apple"),
    MANUAL("manual"),
    IMPORTED("imported"),
    OPEN_AI("openAI"),
    ;

    companion object {
        fun fromRaw(raw: String?): TranslationOrigin? = entries.firstOrNull { it.raw == raw }
    }
}

/** The languages a new book may use, with the iOS canonical form (`pl`, `en`, …). */
object SourceLanguage {
    const val ACTIVE_KEY = "source-language.active.v1"
    const val NEW_BOOK_KEY = "source-language.new-book.v1"
    val supportedCodes: List<String> = listOf("en", "fr", "es", "de", "it", "pl")

    fun canonical(code: String): String = code.trim().lowercase().substringBefore(
        '-',
    ).substringBefore('_').ifEmpty { "pl" }

    fun isSupported(code: String): Boolean = canonical(code) in supportedCodes
}
