package com.rubleuskia.foreignlanguagelearner.network.report

import android.os.Build
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.text.GraphemeBoundaries
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

/** What the user thinks is wrong with the highlighted text at the reported moment. */
enum class SyncReportKind(val rawValue: String, val title: String) {
    EARLY("early", "Highlight runs ahead of the audio"),
    LATE("late", "Highlight lags behind the audio"),
    WRONG_TEXT("wrong_text", "Highlighted text is not what is spoken"),
    STUCK("stuck", "Highlight is stuck or missing"),
    OTHER("other", "Something else"),
}

/** The library item a report describes; the fields of `LearningItem` the report reads. */
data class SyncReportSource(
    val title: String,
    val builtinLibraryID: String?,
    val sourceLanguageCode: String,
    val resourceRevision: String,
    val tracks: List<LearningTrack>,
)

/**
 * An "out of sync here" report (`POST /v1/sync-reports`). It is captured when the user presses the button, so the playback
 * position and the cues around it describe that moment even if playback continues while the user writes a comment.
 * The wire names are the snake_case the iOS encoder derives.
 */
@Serializable
data class SyncReport(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("report_id") val reportId: String,
    val kind: String,
    val comment: String? = null,
    @SerialName("reported_at") val reportedAt: String,
    val book: Book,
    val track: Track,
    val playback: Playback,
    val segments: List<Segment>,
    val words: List<Word>,
    val client: Client,
) {
    @Serializable
    data class Book(
        val title: String,
        @SerialName("library_id") val libraryId: String?,
        val language: String,
        @SerialName("resource_revision") val resourceRevision: String,
        @SerialName("track_count") val trackCount: Int,
    )

    @Serializable
    data class Track(
        val id: String,
        val title: String,
        val index: Int,
        val duration: Double,
        @SerialName("alignment_status") val alignmentStatus: String,
        @SerialName("has_word_timings") val hasWordTimings: Boolean,
    )

    @Serializable
    data class Playback(val position: Double, val rate: Double, val playing: Boolean, val mode: String)

    @Serializable
    data class Segment(val index: Int, val start: Double?, val end: Double?, val text: String, val active: Boolean)

    @Serializable
    data class Word(val text: String, val start: Double, val end: Double, val spoken: Boolean)

    @Serializable
    data class Client(
        @SerialName("app_version") val appVersion: String,
        val os: String,
        val device: String,
        val locale: String,
    )

    /** `[.sortedKeys, .withoutEscapingSlashes]` with snake_case keys, the bytes the iOS app sends. */
    fun encoded(): ByteArray = SwiftJson.encodeToBytes(
        serializer(),
        this,
        SwiftJson.Format(sortedKeys = true, escapesSlashes = false),
    )

    /** What the player was doing when the report was made. */
    data class PlaybackState(val position: Double, val rate: Double, val playing: Boolean, val mode: String)

    companion object {
        /** The server rejects a larger body; the clipping below keeps a report well under it. */
        const val MAXIMUM_BODY_BYTES = 16 * 1024
        private const val NEIGHBOUR_CUES = 3
        private const val WORD_WINDOW = 40
        private const val WORDS_BEFORE = 20
        private const val TEXT_LIMIT = 600
        private const val WORD_LIMIT = 80
        private const val TITLE_LIMIT = 300
        private const val LANGUAGE_LIMIT = 20
        private const val REVISION_LIMIT = 120
        private const val ID_LIMIT = 200
        const val CLIENT_FIELD_LIMIT = 40

        /**
         * The active cue (or the last cue started before the position) with three cues on each side, and up to 40 word
         * timings around the position; texts are clipped to the server limits.
         */
        fun capture(
            item: SyncReportSource,
            track: LearningTrack,
            document: TranscriptDocument,
            playback: PlaybackState,
            client: Client,
        ): SyncReport = capture(item, track, document, playback, client, Instant.now())

        @Suppress("LongParameterList")
        internal fun capture(
            item: SyncReportSource,
            track: LearningTrack,
            document: TranscriptDocument,
            playback: PlaybackState,
            client: Client,
            now: Instant,
        ): SyncReport {
            val trackIndex = item.tracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            return SyncReport(
                reportId = UUID.randomUUID().toString().lowercase(Locale.ROOT),
                kind = SyncReportKind.OTHER.rawValue,
                comment = null,
                reportedAt = DateTimeFormatter.ISO_INSTANT.format(now.truncatedTo(ChronoUnit.SECONDS)),
                book = Book(
                    title = clip(item.title, TITLE_LIMIT),
                    libraryId = item.builtinLibraryID,
                    language = clip(item.sourceLanguageCode, LANGUAGE_LIMIT),
                    resourceRevision = clip(item.resourceRevision, REVISION_LIMIT),
                    trackCount = maxOf(item.tracks.size, 1),
                ),
                track = Track(
                    id = clip(track.id, ID_LIMIT),
                    title = clip(track.title, TITLE_LIMIT),
                    index = trackIndex,
                    duration = finite(track.duration) ?: 0.0,
                    alignmentStatus = track.alignmentStatus.rawValue,
                    hasWordTimings = track.wordTimingsFilename != null,
                ),
                playback = Playback(
                    position = maxOf(0.0, finite(playback.position) ?: 0.0),
                    rate = if (playback.rate > 0) playback.rate else 1.0,
                    playing = playback.playing,
                    mode = playback.mode,
                ),
                segments = segments(document, playback.position),
                words = words(document, playback.position),
                client = client,
            )
        }

        private fun segments(document: TranscriptDocument, position: Double): List<Segment> {
            if (document.segments.isEmpty()) return emptyList()
            val active = document.activeSegment(position)
            val anchor = active ?: document.segments.indexOfLast {
                (it.start ?: Double.POSITIVE_INFINITY) <= position
            }.coerceAtLeast(0)
            val window = maxOf(0, anchor - NEIGHBOUR_CUES)..minOf(document.segments.size - 1, anchor + NEIGHBOUR_CUES)
            return window.map { index ->
                val segment = document.segments[index]
                Segment(
                    index = document.sourceIndices.getOrNull(index) ?: index,
                    start = finite(segment.start),
                    end = finite(segment.end),
                    text = clip(segment.text, TEXT_LIMIT),
                    active = index == active,
                )
            }
        }

        private fun words(document: TranscriptDocument, position: Double): List<Word> {
            val text = document.text
            val timings = document.wordTimings
            val nearest = timings.indexOfFirst { it.end >= position }.takeIf { it >= 0 } ?: maxOf(0, timings.size - 1)
            val lower = maxOf(0, minOf(nearest - WORDS_BEFORE, timings.size - WORD_WINDOW))
            return timings.subList(lower, minOf(timings.size, lower + WORD_WINDOW)).map {
                Word(
                    text = if (it.range.end <= text.length) {
                        clip(text.substring(it.range.location, it.range.end), WORD_LIMIT)
                    } else {
                        ""
                    },
                    start = it.start,
                    end = it.end,
                    spoken = it.isSpoken,
                )
            }
        }

        /** `SyncReport.currentClient`: the app version from the caller, `Android <release>` and the device model, 40 characters each. */
        fun currentClient(appVersion: String, locale: String = Locale.getDefault().toString()): Client = Client(
            appVersion = clip(appVersion, CLIENT_FIELD_LIMIT),
            os = clip("Android ${Build.VERSION.RELEASE ?: "unknown"}", CLIENT_FIELD_LIMIT),
            device = clip(Build.MODEL?.takeIf { it.isNotEmpty() } ?: "unknown", CLIENT_FIELD_LIMIT),
            locale = clip(locale, CLIENT_FIELD_LIMIT),
        )

        private fun finite(value: Double?): Double? = value?.takeIf { it.isFinite() && it >= 0 }

        /** Control characters other than newline and tab removed, then the first `limit` grapheme clusters. */
        fun clip(value: String, limit: Int): String {
            val clean = StringBuilder()
            var index = 0
            while (index < value.length) {
                val point = value.codePointAt(index)
                val control = Character.getType(point) == Character.CONTROL.toInt()
                if (!control || point == '\n'.code || point == '\t'.code) clean.appendCodePoint(point)
                index += Character.charCount(point)
            }
            val text = clean.toString()
            var offset = 0
            var clusters = 0
            while (offset < text.length && clusters < limit) {
                offset = GraphemeBoundaries.clusterEnd(text, offset)
                clusters += 1
            }
            return text.substring(0, offset)
        }
    }
}
