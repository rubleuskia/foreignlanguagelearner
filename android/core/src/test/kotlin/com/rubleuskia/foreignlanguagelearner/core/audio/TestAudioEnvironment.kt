package com.rubleuskia.foreignlanguagelearner.core.audio

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import java.util.UUID

/** An in-memory stand-in for the profile storage: every media file exists, subtitles come from a map. */
class TestAudioEnvironment(
    private val documents: Map<String, TranscriptDocument> = emptyMap(),
    private val exists: (String) -> Boolean = { true },
) : PhraseAudioEnvironment {
    override fun mediaPath(itemID: UUID, filename: String): String = "Library/$itemID/$filename"

    override fun fileExists(path: String): Boolean = exists(path)

    override fun loadTrackDocument(itemID: UUID, track: LearningTrack): TranscriptDocument? = documents[track.id]
}

fun legacyItem(
    id: UUID = UUID.randomUUID(),
    title: String = "Story",
    mediaFilename: String,
    duration: Double,
    segments: List<com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment> = emptyList(),
    tracks: List<LearningTrack> = emptyList(),
    resourceRevision: String = "",
): PhraseAudioSourceResolver.ItemSnapshot = PhraseAudioSourceResolver.ItemSnapshot.of(
    id = id,
    title = title,
    mediaFilename = mediaFilename,
    duration = duration,
    segments = segments,
    resourceRevision = resourceRevision,
    tracks = tracks,
)

fun entry(
    text: String,
    item: PhraseAudioSourceResolver.ItemSnapshot,
    segmentIndex: Int? = null,
    audioStart: Double? = null,
    audioEnd: Double? = null,
    sourceTrackID: String? = null,
): PhraseAudioSourceResolver.EntrySnapshot = PhraseAudioSourceResolver.EntrySnapshot(
    text = text,
    localSourceItemID = item.id,
    sourceItemID = item.id,
    sourceTrackID = sourceTrackID,
    segmentIndex = segmentIndex,
    audioStart = audioStart,
    audioEnd = audioEnd,
)
