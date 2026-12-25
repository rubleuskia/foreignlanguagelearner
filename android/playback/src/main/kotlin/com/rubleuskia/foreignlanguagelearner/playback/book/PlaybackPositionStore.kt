package com.rubleuskia.foreignlanguagelearner.playback.book

import android.net.Uri
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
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
 * Whether the audio of a book may be loaded and started from outside its screen. The app closes catalog books that
 * were added with Premium once it has ended; the default leaves every book open.
 */
fun interface BookPlaybackAccess {
    /** Why the audio of the book stays closed, as the message the player shows; null when it may play. */
    fun refusal(itemID: UUID): LocalizableMessage?

    companion object {
        val OPEN = BookPlaybackAccess { null }
    }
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
