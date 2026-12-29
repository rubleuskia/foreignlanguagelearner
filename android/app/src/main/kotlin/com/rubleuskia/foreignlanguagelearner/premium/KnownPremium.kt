package com.rubleuskia.foreignlanguagelearner.premium

import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.premium.PlanLimits
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.Instant

/** Whether the open account has Premium, as far as the device knows without asking the backend. */
fun interface KnownPremium {
    /** Null while nothing is known: a guest, an operator, an account without an answer or with one too old. */
    fun states(): Flow<Boolean?>
}

/** [KnownPremium] over the snapshot that [RecordingPremiumBackend] keeps in the open profile. */
class StoredPremium(
    private val profiles: ProfileScopeManager,
    private val now: () -> Long = { Instant.now().epochSecond },
) : KnownPremium {
    override fun states(): Flow<Boolean?> =
        profiles.active.value?.entry?.settings()?.knownPremium(now) ?: flowOf(null)
}

/** The same for one profile, whichever is open. */
fun ProfileSettings.knownPremium(now: () -> Long = { Instant.now().epochSecond }): Flow<Boolean?> =
    premiumSnapshot.map { CatalogBookAccess.knownPremium(it, now()) }.distinctUntilChanged()

/**
 * What the account backend last said about the plans: kept with the snapshot, so the screens show the numbers and know
 * whether to offer Premium without asking. A guest, an operator and an account that was never online have neither.
 */
data class PremiumTerms(
    /** Premium is sold to this account on this device (`library.google_purchases` was in the answer). */
    val onSale: Boolean = false,
    /** The numbers of the plans; no screen shows a number of its own instead. */
    val limits: PlanLimits? = null,
)

/** The terms of the profile that is open, following every change of profile and every answer of the backend. */
@OptIn(ExperimentalCoroutinesApi::class)
fun ProfileScopeManager.premiumTerms(): Flow<PremiumTerms> = active
    .flatMapLatest { open -> open?.entry?.settings()?.premiumSnapshot ?: flowOf(null) }
    .map { PremiumTerms(onSale = it?.onSale == true, limits = it?.limits) }
    .distinctUntilChanged()
