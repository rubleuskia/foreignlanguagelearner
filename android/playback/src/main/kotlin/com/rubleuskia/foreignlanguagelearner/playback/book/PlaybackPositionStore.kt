package com.rubleuskia.foreignlanguagelearner.playback.book

import android.net.Uri
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import java.util.UUID

/** The part of a library item the book controller plays: the counterpart of `LearningItem` for `open(item:)`. */
data class BookPlaybackItem(
    val id: UUID,
    val title: String,
    val tracks: List<LearningTrack>,
    val lastTrackID: String? = null,
    val lastPosition: Double = 0.0,
)

/** Where a track's media file lives; the app binds it to the profile's `Library/<id>/` folder. */
fun interface BookMediaLocator {
    fun mediaUri(itemID: UUID, filename: String): Uri
}

/**
 * What `BookPlaybackController.snapshot(into:)` wrote on the item: the active track, the global position and
 * every track's last position, each clamped to its duration.
 */
data class PlaybackPositionSnapshot(
    val lastTrackID: String,
    val lastPosition: Double,
    val trackPositions: Map<String, Double>,
)

/** Persists playback positions; `data` implements it on the library repository, the default keeps them in memory. */
interface PlaybackPositionStore {
    suspend fun save(itemID: UUID, snapshot: PlaybackPositionSnapshot)
}

class InMemoryPlaybackPositionStore : PlaybackPositionStore {
    private val snapshots = mutableMapOf<UUID, PlaybackPositionSnapshot>()

    val saved: Map<UUID, PlaybackPositionSnapshot> get() = snapshots.toMap()

    override suspend fun save(itemID: UUID, snapshot: PlaybackPositionSnapshot) {
        snapshots[itemID] = snapshot
    }
}
