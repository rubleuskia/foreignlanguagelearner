package com.rubleuskia.foreignlanguagelearner.data.importing

import android.media.MediaMetadataRetriever
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What an import needs to know about a media file: the playable duration and whether it carries video. */
data class MediaInfo(val duration: Double, val hasAudio: Boolean, val hasVideo: Boolean)

/** Reads media metadata; the Robolectric tests substitute a fake because the JVM has no codecs. */
interface MediaProbe {
    /** [name] is what the user calls the file: the staged copy has a name of its own. */
    @Throws(BookImportException::class)
    suspend fun probe(file: File, name: String): MediaInfo
}

/** `MediaMetadataRetriever` on `Dispatchers.IO`, the Android counterpart of `AVURLAsset.load(.duration)`. */
class MediaMetadataRetrieverProbe : MediaProbe {
    override suspend fun probe(file: File, name: String): MediaInfo = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            try {
                retriever.setDataSource(file.path)
            } catch (error: IllegalArgumentException) {
                throw BookImportException(LocalizableMessage("Audio cannot be played: %@", name), error)
            } catch (@Suppress("TooGenericExceptionCaught") error: RuntimeException) {
                // The retriever reports an unreadable container as a bare RuntimeException.
                throw BookImportException(LocalizableMessage("Audio cannot be played: %@", name), error)
            }
            val millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: throw BookImportException(LocalizableMessage("Audio has invalid duration: %@", name))
            val duration = millis / MILLIS_PER_SECOND
            if (!duration.isFinite() || duration <= 0) {
                throw BookImportException(LocalizableMessage("Audio has invalid duration: %@", name))
            }
            MediaInfo(
                duration = duration,
                hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
                hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes",
            )
        } finally {
            retriever.release()
        }
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000.0
    }
}
