package com.rubleuskia.foreignlanguagelearner.data.youtube

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParseException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.model.iosString
import java.util.UUID

/**
 * Replaces the subtitles of a YouTube item with a new capture of the same video (`YouTubeTranscriptUpdateService`
 * on iOS): the identity, the saved position, the cover and the dictionary entries stay; the reading offset and the
 * completion reset, the resource revision changes, and the entries lose their cue indices because the segmentation
 * changed. The row and the entries are written in one transaction, so a failure leaves everything as it was.
 */
class YouTubeTranscriptUpdateService(private val database: ProfileDatabase) {
    /**
     * [language] is the primary subtag the user confirmed; it must be the one of the capture. [expectedRevision] is
     * the `resourceRevision` the import screen started from; a different one means the item changed meanwhile.
     */
    @Suppress("ThrowsCount")
    @Throws(YouTubeImportException::class, TranscriptParseException::class, ReadingVocabularyException::class)
    suspend fun replace(
        payload: YouTubeImport,
        language: String,
        itemID: UUID,
        expectedRevision: String? = null,
    ): LearningItemEntity {
        val value = payload.validated()
        VocabularyTokenizer.language(language)
        if (value.primaryLanguage != language) {
            throw TranscriptParseException("Choose different subtitles to change their language.")
        }
        return database.withTransaction {
            val item = database.learningItems().get(itemID)
            if (item == null || item.youtubeVideoID != value.videoID) {
                throw TranscriptParseException("Open the original YouTube video to replace its subtitles.")
            }
            if (expectedRevision != null && expectedRevision != item.resourceRevision) {
                throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
            }
            val entries = database.dictionaryEntries().all()
                .filter { (it.localSourceItemID ?: it.sourceItemID) == item.id }
            val updated = item.copy(
                segments = value.segments,
                sourceLanguageCode = language,
                duration = value.duration,
                lastPosition = minOf(value.duration, item.lastPosition),
                readingCharacterOffset = 0,
                isBookCompleted = false,
                resourceRevision = UUID.randomUUID().iosString(),
                youtubeSourceURL = value.watchURL,
            )
            database.learningItems().upsert(updated)
            // Dictionary entries keep their original text and language, but old cue indices no longer apply.
            database.dictionaryEntries().upsert(entries.map { it.copy(segmentIndex = null) })
            updated
        }
    }
}
