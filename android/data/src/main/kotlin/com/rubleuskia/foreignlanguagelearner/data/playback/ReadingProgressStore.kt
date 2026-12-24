package com.rubleuskia.foreignlanguagelearner.data.playback

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import java.util.UUID

/**
 * The place of a reader who does not follow the audio: `readingCharacterOffset`, the first visible character of
 * the full text on the item, and of a synchronized chapter on its track. Written read-modify-write in a
 * transaction, so a position save never undoes a completion saved meanwhile.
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

    /** `null` when the chapter follows its audio again. */
    suspend fun saveChapterOffset(itemID: UUID, trackID: String, offset: Int?) {
        val db = database() ?: return
        db.withTransaction {
            val item = db.learningItems().get(itemID) ?: return@withTransaction
            val tracks = item.tracks.map {
                if (it.id == trackID) it.copy(readingCharacterOffset = offset?.coerceAtLeast(0)) else it
            }
            if (tracks != item.tracks) db.learningItems().upsert(item.copy(tracks = tracks))
        }
    }
}
