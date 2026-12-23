package com.rubleuskia.foreignlanguagelearner.data.playback

import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.playback.book.PlaybackPositionSnapshot
import com.rubleuskia.foreignlanguagelearner.playback.book.PlaybackPositionStore
import java.util.UUID

/**
 * `BookPlaybackController.snapshot(into:)` on the Room item: the active track, the global position and every
 * track's last position, written in one transaction so a concurrent completion never loses a field. A legacy
 * single-file item (no tracks, played as one `legacy` track) keeps only `lastPosition`, as the local reader did.
 * The database is resolved per call because the active profile, and with it the database, can change; a save that
 * lands after the profile closed (the reader releasing its player during a profile switch) is dropped, not crashed on.
 */
class RoomPlaybackPositionStore(private val database: () -> ProfileDatabase?) : PlaybackPositionStore {
    override suspend fun save(itemID: UUID, snapshot: PlaybackPositionSnapshot) {
        val db = database() ?: return
        db.withTransaction {
            val item = db.learningItems().get(itemID) ?: return@withTransaction
            db.learningItems().upsert(applied(item, snapshot))
        }
    }

    companion object {
        /** The item with the snapshot applied; shared with the tests so the mapping is checked without Room. */
        fun applied(item: LearningItemEntity, snapshot: PlaybackPositionSnapshot): LearningItemEntity {
            if (item.tracks.isEmpty()) return item.copy(lastPosition = snapshot.lastPosition)
            val tracks = item.tracks.map { track ->
                val position = snapshot.trackPositions[track.id] ?: return@map track
                track.copy(lastPosition = position.coerceIn(0.0, track.duration))
            }
            val trackID = snapshot.lastTrackID.takeIf { id -> tracks.any { it.id == id } } ?: item.lastTrackID
            return item.copy(tracks = tracks, lastTrackID = trackID, lastPosition = snapshot.lastPosition)
        }
    }
}
