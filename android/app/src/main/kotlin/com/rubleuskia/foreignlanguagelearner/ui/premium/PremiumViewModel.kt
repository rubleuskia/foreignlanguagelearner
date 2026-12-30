package com.rubleuskia.foreignlanguagelearner.ui.premium

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.premium.CatalogBookGate
import com.rubleuskia.foreignlanguagelearner.premium.PremiumModel
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPlan
import com.rubleuskia.foreignlanguagelearner.premium.PremiumState
import com.rubleuskia.foreignlanguagelearner.premium.PremiumTerms
import com.rubleuskia.foreignlanguagelearner.premium.premiumTerms
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The Premium screen over the process-wide [PremiumModel]; for the app shell, the recovery of missed purchases and the
 * check of Premium that closes catalog books when it has ended.
 */
@HiltViewModel
class PremiumViewModel @Inject constructor(
    private val model: PremiumModel,
    val account: AccountModel,
    private val gate: CatalogBookGate,
    profiles: ProfileScopeManager,
) : ViewModel() {
    val state: StateFlow<PremiumState> = model.state

    /** For every screen of the open profile: whether Premium is sold to this account, and the numbers of the plans. */
    val terms: StateFlow<PremiumTerms> = profiles.premiumTerms()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), PremiumTerms())
    private var loading: Job? = null

    fun load() {
        loading?.cancel()
        loading = viewModelScope.launch { model.load() }
    }

    fun refresh() {
        viewModelScope.launch { model.refresh() }
    }

    /** After the books in the cloud were shown: one may have been deleted. */
    fun reloadUsage() {
        viewModelScope.launch { model.loadUsage() }
    }

    /** When the app comes to the screen. */
    fun recover() {
        viewModelScope.launch { model.recover() }
        viewModelScope.launch { gate.foreground() }
    }

    fun buy(activity: Activity, plan: PremiumPlan) = model.buy(activity, plan)

    fun restore() = model.restore()

    fun retry() = model.retry()

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/** What the Premium screen can do. */
data class PremiumActions(
    val buy: (PremiumPlan) -> Unit,
    /** Loads the limits and the prices again. */
    val reload: () -> Unit,
    val restore: () -> Unit,
    val retry: () -> Unit,
    /** Opens the subscription in Google Play. */
    val manage: (productId: String) -> Unit,
    /** Opens the books in the cloud. */
    val manageStorage: () -> Unit = {},
)
