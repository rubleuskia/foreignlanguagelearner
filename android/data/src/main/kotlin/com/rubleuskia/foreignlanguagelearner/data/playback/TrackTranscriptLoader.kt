package com.rubleuskia.foreignlanguagelearner.data.playback

import com.rubleuskia.foreignlanguagelearner.core.audio.WordAudioTimingFile
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParseException
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import java.io.File

/**
 * The subtitles of a track with its word-timing sidecar applied (`TrackTranscriptLoader` in
 * `WordAudioTiming.swift`): a missing or corrupt sidecar leaves cue playback available. The last eight
 * documents stay cached by track, duration and the files' size and modification time.
 */
object TrackTranscriptLoader {
    private const val CACHE_LIMIT = 8
    private val cache = object : LinkedHashMap<String, TranscriptDocument>(CACHE_LIMIT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TranscriptDocument>?): Boolean =
            size > CACHE_LIMIT
    }

    @Throws(BookManifestException::class, TranscriptParseException::class)
    fun load(track: LearningTrack, directory: File): TranscriptDocument {
        val filename = track.subtitleFilename ?: throw BookManifestException("Track has no subtitles.")
        val subtitle = File(directory, filename)
        val timings = track.wordTimingsFilename?.let { File(directory, it) }
        val key = "${track.id}:${track.duration}:${signature(subtitle)}:${timings?.let(::signature) ?: ""}"
        synchronized(cache) { cache[key] }?.let { return it }
        var document = TranscriptParser.parse(subtitle.readText(Charsets.UTF_8), subtitle.extension)
        if (timings != null) {
            document = runCatching {
                WordAudioTimingFile.decode(timings.readBytes()).applying(document, track.id, track.duration)
            }.getOrDefault(document)
        }
        synchronized(cache) { cache[key] = document }
        return document
    }

    private fun signature(file: File): String = "${file.path}:${file.length()}:${file.lastModified()}"
}
