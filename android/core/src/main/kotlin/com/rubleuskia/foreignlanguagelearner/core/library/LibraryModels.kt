package com.rubleuskia.foreignlanguagelearner.core.library

import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.abs

/** A chapter of a legacy (single media file) item: the planner cuts the recording into parts. */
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

    val rawValue: String
        get() = when (this) {
            ALIGNED -> "aligned"
            REVIEW_REQUIRED -> "review-required"
            UNTIMED -> "untimed"
        }
}

/** One audio track of a book package, as stored on the library item. */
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
    /** The place in the chapter the reader went to away from the audio; `null` while the text follows the audio. */
    val readingCharacterOffset: Int? = null,
)

object LearningPartPlanner {
    fun makeParts(segments: List<TranscriptSegment>, duration: Double, targetDuration: Double): List<LearningPart> {
        if (duration <= 0 || targetDuration <= 0 || segments.none { it.start != null && it.end != null }) return emptyList()
        val cueEnds = segments.mapNotNull { it.end }.filter { it > 0 && it < duration }.sorted()
        val parts = mutableListOf<LearningPart>()
        var start = 0.0
        while (duration - start > targetDuration) {
            val target = start + targetDuration
            val boundary = cueEnds.minByOrNull { abs(it - target) } ?: target
            if (boundary <= start) break
            parts.add(LearningPart(start = start, end = boundary))
            start = boundary
        }
        if (start < duration) parts.add(LearningPart(start = start, end = duration))
        return if (parts.size > 1) parts else emptyList()
    }
}

/** `LearningItem.readingProgress` and `partIndex(containing:)` without the stored model. */
object ReadingProgress {
    fun of(isBookCompleted: Boolean, tracks: List<LearningTrack>, parts: List<LearningPart>): Double {
        if (isBookCompleted) return 1.0
        val chapters: List<Pair<Double, Boolean>> = if (tracks.isEmpty()) {
            parts.map { (it.end - it.start) to it.isCompleted }
        } else {
            tracks.map { it.duration to it.isCompleted }
        }
        val valid = chapters.filter { it.first.isFinite() && it.first > 0 }
        val total = valid.sumOf { it.first }
        if (total <= 0) return 0.0
        return valid.filter { it.second }.sumOf { it.first } / total
    }

    fun partIndex(parts: List<LearningPart>, position: Double): Int =
        parts.indexOfFirst { position >= it.start && position < it.end }.takeIf { it >= 0 } ?: 0
}

sealed class BookSynchronizationState {
    data object Synced : BookSynchronizationState()
    data object ReviewRequired : BookSynchronizationState()
    data class PartlySynced(val hasReview: Boolean) : BookSynchronizationState()
    data object Untimed : BookSynchronizationState()

    companion object {
        fun resolve(tracks: List<LearningTrack>): BookSynchronizationState {
            val timed = tracks.filter { it.alignmentStatus.hasTimedTranscript }
            val hasReview = tracks.any { it.alignmentStatus == TrackAlignmentStatus.REVIEW_REQUIRED }
            if (timed.isEmpty()) return Untimed
            if (timed.size != tracks.size) return PartlySynced(hasReview)
            return if (hasReview) ReviewRequired else Synced
        }
    }
}

/** The playable tracks of an item: a legacy single-file item is presented as one `legacy` track. */
data class BookMediaDescriptor(val tracks: List<Track>, val isLegacy: Boolean) {
    data class Track(
        val id: String,
        val title: String,
        val mediaFilename: String,
        val subtitleFilename: String?,
        val duration: Double,
        val alignmentStatus: TrackAlignmentStatus,
    )

    fun track(id: String?): Track? {
        if (id == null) return if (isLegacy) tracks.firstOrNull() else null
        return tracks.firstOrNull { it.id == id }
    }

    companion object {
        fun of(
            title: String,
            mediaFilename: String,
            transcriptFilename: String,
            duration: Double,
            segments: List<TranscriptSegment>,
            tracks: List<LearningTrack>,
        ): BookMediaDescriptor {
            val hasAudio = mediaFilename.isNotEmpty() || tracks.isNotEmpty()
            if (tracks.isEmpty() && hasAudio) {
                val status = if (segments.firstOrNull()?.start == null) TrackAlignmentStatus.UNTIMED else TrackAlignmentStatus.ALIGNED
                val legacy = Track(
                    id = "legacy",
                    title = title,
                    mediaFilename = mediaFilename,
                    subtitleFilename = transcriptFilename,
                    duration = duration,
                    alignmentStatus = status,
                )
                return BookMediaDescriptor(tracks = listOf(legacy), isLegacy = true)
            }
            return BookMediaDescriptor(
                tracks = tracks.map {
                    Track(
                        id = it.id,
                        title = it.title,
                        mediaFilename = it.mediaFilename,
                        subtitleFilename = it.subtitleFilename,
                        duration = it.duration,
                        alignmentStatus = it.alignmentStatus,
                    )
                },
                isLegacy = false,
            )
        }
    }
}
