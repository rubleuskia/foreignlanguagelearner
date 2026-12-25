package com.rubleuskia.foreignlanguagelearner.data.premium

import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.util.UUID

/**
 * Which books of the open profile are closed because Premium has ended, by [CatalogBookAccess] over the profile's
 * stored [PremiumSnapshot]. Kept in memory for what cannot wait for the database: the lock badges of the shelf and the
 * player, which is asked from the system's media buttons. One instance per open profile.
 */
class CatalogBookLocks(
    items: Flow<List<LearningItemEntity>>,
    snapshots: Flow<PremiumSnapshot?>,
    scope: CoroutineScope,
    private val now: () -> Long = { Instant.now().epochSecond },
) {
    /** The catalog id of every catalog book in the library; own books and videos have none. */
    private val catalogIds: StateFlow<Map<UUID, String>> = items
        .map { books -> books.mapNotNull { book -> book.builtinLibraryID?.let { book.id to it } }.toMap() }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private val snapshot: StateFlow<PremiumSnapshot?> = snapshots.stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * The books that do not open now, each with the reason. Told again when the library or the snapshot changes; the
     * snapshot's clock moves every time the app comes to the screen.
     */
    val closed: Flow<Map<UUID, CatalogBookAccess.State>> = combine(catalogIds, snapshot) { ids, stored ->
        val time = now()
        ids.mapValues { CatalogBookAccess.state(it.value, stored, time) }
            .filterValues { it != CatalogBookAccess.State.OPEN }
    }.distinctUntilChanged()

    /** The state of one book at this moment; open until the library and the snapshot are read. */
    fun state(itemID: UUID): CatalogBookAccess.State =
        CatalogBookAccess.state(catalogIds.value[itemID], snapshot.value, now())
}
