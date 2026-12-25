package com.rubleuskia.foreignlanguagelearner.premium

import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

/**
 * Keeps every answer of the account backend about Premium for the open profile ([PremiumSnapshot]), so that catalog
 * books close when Premium has ended, also without a connection. The one place where the snapshot is written: whoever
 * asks the backend, the purchase included, goes through here. An answer without limits (an operator) removes it; a
 * guest and an answer that arrives after the account changed leave everything as it was.
 */
class RecordingPremiumBackend(
    private val backend: PremiumBackend,
    private val profiles: ProfileScopeManager,
    private val now: () -> Long = { Instant.now().epochSecond },
) : PremiumBackend by backend {
    override suspend fun allowance(): LibraryAllowance? = recorded { backend.allowance() }

    override suspend fun activate(purchaseToken: String): LibraryAllowance =
        recorded { backend.activate(purchaseToken) }

    private suspend fun <T : LibraryAllowance?> recorded(request: suspend () -> T): T {
        val asked = profiles.active.value
        val account = backend.account()
        val answer = request()
        if (asked != null && account != null && backend.account() == account) {
            profiles.finish { entry ->
                if (entry === asked.entry) entry.settings().setPremiumSnapshot(answer?.snapshot(now()))
            }
        }
        return answer
    }
}

/**
 * Whether a catalog book of the open profile opens ([CatalogBookAccess] over the profile's [PremiumSnapshot]), and the
 * questions to the backend that keep the snapshot fresh. [backend] is the recording one: asking it is what replaces
 * the snapshot. One instance for the process.
 */
class CatalogBookGate(
    private val backend: PremiumBackend,
    private val profiles: ProfileScopeManager,
    private val now: () -> Long = { Instant.now().epochSecond },
    private val checkTimeoutMillis: Long = CHECK_TIMEOUT_MILLIS,
) {
    /** The profile and the time of the last question asked from here. */
    @Volatile
    private var asked: Pair<String, Long>? = null

    /**
     * When the app comes to the screen: the snapshot's clock moves on, and a signed-in account is asked about again
     * unless it was within the last [REFRESH_SECONDS]. Silent: the learner asked for nothing.
     */
    suspend fun foreground() {
        val open = profiles.active.value ?: return
        // The player asks the locks from the system's media buttons and cannot wait for them to be read.
        open.entry.catalogBookLocks()
        val time = now()
        val snapshot = open.entry.settings().advancePremiumClock(time)
        if (backend.account() == null) return
        val last = listOfNotNull(snapshot?.checkedAt, asked?.takeIf { it.first == open.profile.id }?.second)
        if (last.none { time - it in 0 until REFRESH_SECONDS }) refresh()
    }

    /** What the device knows now, without asking anybody; the snapshot's clock moves on. */
    suspend fun stored(catalogId: String?): CatalogBookAccess.State {
        val open = profiles.active.value
        if (catalogId == null || open == null) return CatalogBookAccess.State.OPEN
        val time = now()
        return CatalogBookAccess.state(catalogId, open.entry.settings().advancePremiumClock(time), time)
    }

    /**
     * For a book that [stored] keeps closed: asks the backend first and decides by its answer; without one within
     * [CHECK_TIMEOUT_MILLIS] the stored decision stands.
     */
    suspend fun checked(catalogId: String): CatalogBookAccess.State {
        if (backend.account() != null) withTimeoutOrNull(checkTimeoutMillis) { refresh() }
        return stored(catalogId)
    }

    /** The state of the book with every change of the snapshot: a purchase, a free place, a new answer. */
    fun states(catalogId: String): Flow<CatalogBookAccess.State> {
        val open = profiles.active.value ?: return flowOf(CatalogBookAccess.State.OPEN)
        return open.entry.settings().premiumSnapshot
            .map { CatalogBookAccess.state(catalogId, it, now()) }
            .distinctUntilChanged()
    }

    private suspend fun refresh() {
        profiles.active.value?.let { asked = it.profile.id to now() }
        try {
            backend.allowance()
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            // No connection or no answer: what the device knows stands.
        }
    }

    companion object {
        /** A return to the app asks the backend at most this often. */
        const val REFRESH_SECONDS = 10 * 60L

        /** How long opening a closed book waits for the backend. */
        const val CHECK_TIMEOUT_MILLIS = 5_000L
    }
}
