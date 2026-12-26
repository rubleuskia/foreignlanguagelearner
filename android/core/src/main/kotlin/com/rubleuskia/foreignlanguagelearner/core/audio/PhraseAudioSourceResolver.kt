package com.rubleuskia.foreignlanguagelearner.core.audio

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import java.util.UUID

enum class PhraseAudioMode {
    SELECTION,
    SENTENCE,
    ;

    val title: String get() = if (this == SELECTION) "Selected word" else "Whole phrase"
}

data class PhraseAudioSource(
    val identity: Identity,
    val itemTitle: String,
    val usesWordTimings: Boolean = false,
    val mode: PhraseAudioMode? = null,
) {
    /** The file path replaces the iOS `URL`; equality still identifies the same clip of the same track. */
    data class Identity(
        val itemID: UUID,
        val trackID: String?,
        val path: String,
        val range: ClosedFloatingPointRange<Double>,
    )

    val playLabel: String
        get() = mode?.let { "Play " + if (it == PhraseAudioMode.SELECTION) "selected word" else "whole phrase" }
            ?: if (usesWordTimings) "Play phrase" else "Play context"

    val pauseLabel: String
        get() = mode?.let { "Pause " + if (it == PhraseAudioMode.SELECTION) "selected word" else "whole phrase" }
            ?: if (usesWordTimings) "Pause phrase" else "Pause context"
}

/** A dictionary context: the surrounding text and the UTF-16 selection inside it. */
data class SelectionContext(val text: String, val selection: Utf16Range)

/** What the reader shows before a selection is saved to the dictionary. */
data class SelectionTranslationPreview(
    val id: UUID = UUID.randomUUID(),
    val selectedText: String,
    val sourceLanguageCode: String,
    val targetLanguageCode: String = "ru",
    val context: SelectionContext?,
    val sourceItemID: UUID,
    val sourceTitle: String,
    val audioRange: ClosedFloatingPointRange<Double>?,
    val phraseAudioRange: ClosedFloatingPointRange<Double>? = null,
    val sourceTrackID: String? = null,
    val segmentIndex: Int? = null,
    val cachedTranslation: String? = null,
)

/**
 * What the resolver needs from the profile storage: where a media file lives, whether it exists and
 * the parsed subtitles of a track (`TrackTranscriptLoader` on iOS).
 */
interface PhraseAudioEnvironment {
    fun mediaPath(itemID: UUID, filename: String): String

    fun fileExists(path: String): Boolean

    fun loadTrackDocument(itemID: UUID, track: LearningTrack): TranscriptDocument?
}

object PhraseAudioSourceResolver {
    private const val PADDING_SECONDS = 0.5

    /** The dictionary entry fields that pick an audio clip; playback progress and notes are not among them. */
    data class EntrySnapshot(
        val text: String,
        val localSourceItemID: UUID?,
        val sourceItemID: UUID,
        val sourceTrackID: String? = null,
        val segmentIndex: Int? = null,
        val audioStart: Double? = null,
        val audioEnd: Double? = null,
        val phraseAudioStart: Double? = null,
        val phraseAudioEnd: Double? = null,
        val manualAudioStart: Double? = null,
        val manualAudioEnd: Double? = null,
        val manualPhraseAudioStart: Double? = null,
        val manualPhraseAudioEnd: Double? = null,
    )

    /** Playback position and completion do not change an audio source: tracks are stored with both reset. */
    data class ItemSnapshot(
        val id: UUID,
        val title: String,
        val mediaFilename: String,
        val duration: Double,
        val segments: List<TranscriptSegment>,
        val resourceRevision: String,
        val tracks: List<LearningTrack>,
    ) {
        companion object {
            fun of(
                id: UUID,
                title: String,
                mediaFilename: String,
                duration: Double,
                segments: List<TranscriptSegment>,
                resourceRevision: String,
                tracks: List<LearningTrack>,
            ): ItemSnapshot = ItemSnapshot(
                id = id,
                title = title,
                mediaFilename = mediaFilename,
                duration = duration,
                segments = segments,
                resourceRevision = resourceRevision,
                tracks = tracks.map { it.copy(lastPosition = 0.0, isCompleted = false) },
            )
        }
    }

    fun snapshots(items: List<ItemSnapshot>, localID: UUID?, sourceID: UUID): List<ItemSnapshot> =
        items.filter { it.id == sourceID || it.id == localID }

    fun resolve(
        entry: EntrySnapshot,
        items: List<ItemSnapshot>,
        environment: PhraseAudioEnvironment,
        mode: PhraseAudioMode = PhraseAudioMode.SELECTION,
        ignoreManualRange: Boolean = false,
        includePadding: Boolean = true,
    ): PhraseAudioSource? {
        if (mode == PhraseAudioMode.SENTENCE) {
            if (!ignoreManualRange && (entry.manualPhraseAudioStart != null || entry.manualPhraseAudioEnd != null)) {
                val manual = range(start = entry.manualPhraseAudioStart, end = entry.manualPhraseAudioEnd)
                return manual(manual, entry, items, environment, mode)?.copy(mode = PhraseAudioMode.SENTENCE)
            }
            var source = resolve(
                localSourceItemID = entry.localSourceItemID,
                sourceItemID = entry.sourceItemID,
                audioRange = range(start = entry.phraseAudioStart, end = entry.phraseAudioEnd),
                sourceTrackID = entry.sourceTrackID,
                items = items,
                environment = environment,
            )
            source = limited(source)
            if (includePadding) source = padded(source, items)
            return source?.copy(mode = PhraseAudioMode.SENTENCE)
        }
        if (!ignoreManualRange && (entry.manualAudioStart != null || entry.manualAudioEnd != null)) {
            val manual = range(start = entry.manualAudioStart, end = entry.manualAudioEnd)
            val source = manual(manual, entry, items, environment, mode)
            return if (entry.phraseAudioStart != null) source?.copy(mode = PhraseAudioMode.SELECTION) else source
        }
        val storedRange = range(start = entry.audioStart, end = entry.audioEnd)
        val item = items.firstOrNull { it.id == (entry.localSourceItemID ?: entry.sourceItemID) }
            ?: items.firstOrNull { it.id == entry.sourceItemID }
        var audioRange = storedRange
        var usesWordTimings = false
        val index = entry.segmentIndex
        if (item != null && storedRange != null && index != null) {
            val document = when {
                item.tracks.isEmpty() -> TranscriptDocument(segments = item.segments)
                else -> item.tracks.firstOrNull { it.id == entry.sourceTrackID }?.let {
                    environment.loadTrackDocument(
                        item.id,
                        it,
                    )
                }
            }
            if (document != null) {
                val trackDuration = item.tracks.firstOrNull { it.id == entry.sourceTrackID }?.duration ?: item.duration
                val selection = PhraseAudioTiming.savedSelection(entry.text, index, document, storedRange)
                val aligned = selection?.let { PhraseAudioTiming.wordRange(it, document, trackDuration) }
                if (aligned != null) {
                    audioRange = aligned
                    usesWordTimings = true
                } else {
                    audioRange = PhraseAudioTiming.removingLegacyPadding(storedRange, entry.text, index, document)
                }
            }
        }
        var source = resolve(
            localSourceItemID = entry.localSourceItemID,
            sourceItemID = entry.sourceItemID,
            audioRange = audioRange,
            sourceTrackID = entry.sourceTrackID,
            items = items,
            environment = environment,
        )
        source = limited(source)
        if (includePadding) source = padded(source, items)
        source = source?.copy(usesWordTimings = usesWordTimings)
        if (entry.phraseAudioStart != null) source = source?.copy(mode = PhraseAudioMode.SELECTION)
        return source
    }

    fun resolve(preview: SelectionTranslationPreview, items: List<ItemSnapshot>, environment: PhraseAudioEnvironment): PhraseAudioSource? {
        var source = resolve(
            localSourceItemID = preview.sourceItemID,
            sourceItemID = preview.sourceItemID,
            audioRange = preview.audioRange,
            sourceTrackID = preview.sourceTrackID,
            items = items,
            environment = environment,
        )
        val item = items.firstOrNull { it.id == preview.sourceItemID }
        val track = item?.tracks?.firstOrNull { it.id == preview.sourceTrackID }
        val document = track?.let { environment.loadTrackDocument(item.id, it) }
        val index = preview.segmentIndex
        val storedRange = preview.audioRange
        if (item != null && track != null && document != null && index != null && storedRange != null) {
            val selection = PhraseAudioTiming.savedSelection(preview.selectedText, index, document, storedRange)
            val aligned = selection?.let { PhraseAudioTiming.wordRange(it, document, track.duration) }
            if (aligned != null) {
                source = resolve(
                    localSourceItemID = item.id,
                    sourceItemID = item.id,
                    audioRange = aligned,
                    sourceTrackID = track.id,
                    items = items,
                    environment = environment,
                )?.copy(usesWordTimings = true)
            }
        }
        return padded(source, items)
    }

    fun resolve(
        localSourceItemID: UUID?,
        sourceItemID: UUID,
        audioRange: ClosedFloatingPointRange<Double>?,
        sourceTrackID: String? = null,
        items: List<ItemSnapshot>,
        environment: PhraseAudioEnvironment,
    ): PhraseAudioSource? {
        val item = localSourceItemID?.let { localID -> items.firstOrNull { it.id == localID } }
            ?: items.firstOrNull { it.id == sourceItemID }
            ?: return null
        val mediaFilename: String
        val duration: Double
        val sourceDescription: String
        if (item.tracks.isEmpty()) {
            if (sourceTrackID != null) return null
            mediaFilename = item.mediaFilename
            duration = item.duration
            sourceDescription = item.title
        } else {
            if (sourceTrackID == null) return null
            val track = item.tracks.firstOrNull { it.id == sourceTrackID } ?: return null
            mediaFilename = track.mediaFilename
            duration = track.duration
            sourceDescription = "${item.title} · ${track.title}"
        }
        if (!duration.isFinite() || duration <= 0 || audioRange == null || !audioRange.start.isFinite() ||
            !audioRange.endInclusive.isFinite() || audioRange.start < 0
        ) {
            return null
        }
        val end = DecodedDuration.clamped(audioRange.endInclusive, duration) ?: return null
        if (end <= audioRange.start) return null
        val path = environment.mediaPath(item.id, mediaFilename)
        if (!environment.fileExists(path)) return null
        return PhraseAudioSource(
            identity = PhraseAudioSource.Identity(
                itemID = item.id,
                trackID = sourceTrackID,
                path = path,
                range = audioRange.start..end,
            ),
            itemTitle = sourceDescription,
        )
    }

    /**
     * Where the manual boundaries of [entry] may be in [mode]: `PhraseAudioTiming.manualWindow` around the automatic
     * clip. The editor shows this window; `null` when there is no automatic clip to correct.
     */
    fun manualWindow(
        entry: EntrySnapshot,
        items: List<ItemSnapshot>,
        environment: PhraseAudioEnvironment,
        mode: PhraseAudioMode = PhraseAudioMode.SELECTION,
    ): ClosedFloatingPointRange<Double>? {
        val automatic = resolve(entry, items, environment, mode, ignoreManualRange = true) ?: return null
        val duration = duration(automatic, items) ?: return null
        return PhraseAudioTiming.manualWindow(automatic.identity.range, duration)
    }

    /**
     * A manual range corrects the automatic clip, so it plays only inside [manualWindow]. A range that is invalid,
     * or lies wholly outside the window, plays nothing: it never becomes the automatic clip.
     */
    private fun manual(
        range: ClosedFloatingPointRange<Double>?,
        entry: EntrySnapshot,
        items: List<ItemSnapshot>,
        environment: PhraseAudioEnvironment,
        mode: PhraseAudioMode,
    ): PhraseAudioSource? {
        val source = resolve(
            localSourceItemID = entry.localSourceItemID,
            sourceItemID = entry.sourceItemID,
            audioRange = range,
            sourceTrackID = entry.sourceTrackID,
            items = items,
            environment = environment,
        ) ?: return null
        val window = manualWindow(entry, items, environment, mode) ?: return null
        val start = maxOf(source.identity.range.start, window.start)
        val end = minOf(source.identity.range.endInclusive, window.endInclusive)
        if (end <= start) return null
        return source.copy(identity = source.identity.copy(range = start..end))
    }

    private fun duration(source: PhraseAudioSource, items: List<ItemSnapshot>): Double? {
        val item = items.firstOrNull { it.id == source.identity.itemID } ?: return null
        return source.identity.trackID?.let { id -> item.tracks.firstOrNull { it.id == id }?.duration } ?: item.duration
    }

    /** The stored boundaries of a phrase may come from a dictionary file, so the automatic clip has a longest length too. */
    private fun limited(source: PhraseAudioSource?): PhraseAudioSource? {
        val range = source?.identity?.range ?: return null
        val end = minOf(range.endInclusive, range.start + PhraseAudioTiming.LONGEST_CLIP)
        return source.copy(identity = source.identity.copy(range = range.start..end))
    }

    private fun padded(source: PhraseAudioSource?, items: List<ItemSnapshot>): PhraseAudioSource? {
        if (source == null) return null
        val duration = duration(source, items) ?: return null
        val original = source.identity.range
        val start = maxOf(0.0, original.start - PADDING_SECONDS)
        val end = minOf(duration, original.endInclusive + PADDING_SECONDS)
        val range = start..end
        return source.copy(identity = source.identity.copy(range = range))
    }

    private fun range(start: Double?, end: Double?): ClosedFloatingPointRange<Double>? {
        if (start == null || end == null || !start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
        return start..end
    }
}

/** Resolve only when audio inputs change, never on keystrokes, playback ticks or slider drags. */
data class PhraseAudioRequest private constructor(
    val entry: PhraseAudioSourceResolver.EntrySnapshot?,
    val preview: SelectionTranslationPreview?,
    val items: List<PhraseAudioSourceResolver.ItemSnapshot>,
    val mode: PhraseAudioMode,
    val ignoreManualRange: Boolean,
) {
    constructor(
        entry: PhraseAudioSourceResolver.EntrySnapshot,
        items: List<PhraseAudioSourceResolver.ItemSnapshot>,
        mode: PhraseAudioMode = PhraseAudioMode.SELECTION,
        ignoreManualRange: Boolean = false,
    ) : this(
        entry = entry,
        preview = null,
        items = PhraseAudioSourceResolver.snapshots(
            items,
            localID = entry.localSourceItemID,
            sourceID = entry.sourceItemID,
        ),
        mode = mode,
        ignoreManualRange = ignoreManualRange,
    )

    constructor(preview: SelectionTranslationPreview, items: List<PhraseAudioSourceResolver.ItemSnapshot>) : this(
        entry = null,
        preview = preview,
        items = PhraseAudioSourceResolver.snapshots(items, localID = null, sourceID = preview.sourceItemID),
        mode = PhraseAudioMode.SELECTION,
        ignoreManualRange = false,
    )

    fun resolve(environment: PhraseAudioEnvironment): PhraseAudioSource? {
        entry?.let { return PhraseAudioSourceResolver.resolve(it, items, environment, mode, ignoreManualRange) }
        preview?.let { return PhraseAudioSourceResolver.resolve(it, items, environment) }
        return null
    }
}
