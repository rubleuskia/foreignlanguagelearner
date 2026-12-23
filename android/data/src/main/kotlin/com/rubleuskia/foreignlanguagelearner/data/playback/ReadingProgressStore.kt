package com.rubleuskia.foreignlanguagelearner.data.playback

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import java.util.UUID

/**
 * The reading position of a book that is read without following the audio: `readingCharacterOffset`, the
 * first visible character of the full text (`item.readingCharacterOffset = $0` in the iOS readers). Written
 * read-modify-write in a transaction, so a position save never undoes a completion saved meanwhile.
 */
class ReadingProgressStore(private val database: () -> ProfileDatabase?) {
    suspend fun saveReadingOffset(itemID: UUID, offset: Int) {
        val db = database() ?: return
        db.withTransaction {
            val item = db.learningItems().get(itemID) ?: return@withTransaction
            if (item.readingCharacterOffset == offset) return@withTransaction
            db.learningItems().upsert(item.copy(readingCharacterOffset = offset.coerceAtLeast(0)))
        }
    }
}
