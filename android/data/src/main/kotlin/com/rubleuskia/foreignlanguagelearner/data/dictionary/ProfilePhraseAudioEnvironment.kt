package com.rubleuskia.foreignlanguagelearner.data.dictionary

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.audio.WordAudioTimingFile
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import java.io.File
import java.util.UUID

/**
 * The profile's library as the phrase audio resolver reads it (`TrackTranscriptLoader` on iOS): media files under
 * `Library/<itemID>/`, a track's subtitles parsed by `core`, word timings applied when the sidecar exists.
 */
class ProfilePhraseAudioEnvironment(private val paths: LibraryPaths) : PhraseAudioEnvironment {
    override fun mediaPath(itemID: UUID, filename: String): String = File(paths.bookDirectory(itemID), filename).path

    override fun fileExists(path: String): Boolean = File(path).isFile

    override fun loadTrackDocument(itemID: UUID, track: LearningTrack): TranscriptDocument? {
        val subtitle = track.subtitleFilename?.let { File(paths.bookDirectory(itemID), it) } ?: return null
        if (!subtitle.isFile) return null
        val document = runCatching {
            TranscriptParser.parse(subtitle.readText(), SwiftText.pathExtension(subtitle.name))
        }.getOrNull() ?: return null
        val timings = track.wordTimingsFilename?.let { File(paths.bookDirectory(itemID), it) }
        if (timings == null || !timings.isFile) return document
        return runCatching {
            WordAudioTimingFile.decode(timings.readBytes()).applying(document, track.id, track.duration)
        }.getOrDefault(document)
    }
}
