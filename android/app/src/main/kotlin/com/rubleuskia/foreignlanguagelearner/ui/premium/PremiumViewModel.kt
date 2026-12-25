package com.rubleuskia.foreignlanguagelearner.ui.premium

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.premium.CatalogBookGate
import com.rubleuskia.foreignlanguagelearner.premium.PremiumModel
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPlan
import com.rubleuskia.foreignlanguagelearner.premium.PremiumState
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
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
) : ViewModel() {
    val state: StateFlow<PremiumState> = model.state
    private var loading: Job? = null

    fun load() {
        loading?.cancel()
        loading = viewModelScope.launch { model.load() }
    }

    /** When the app comes to the screen. */
    fun recover() {
        viewModelScope.launch { model.recover() }
        viewModelScope.launch { gate.foreground() }
    }

    fun keepCatalogBook(id: String) = model.keepCatalogBook(id)

    fun buy(activity: Activity, plan: PremiumPlan) = model.buy(activity, plan)

    fun restore() = model.restore()

    fun retry() = model.retry()
}

/** What the Premium screen can do. */
data class PremiumActions(
    val buy: (PremiumPlan) -> Unit,
    /** Loads the places and the prices again. */
    val reload: () -> Unit,
    val restore: () -> Unit,
    val retry: () -> Unit,
    /** Opens the subscription in Google Play. */
    val manage: (productId: String) -> Unit,
    /** Takes a free place for the catalog book the page was opened for; null when it was opened for none. */
    val keepBook: (() -> Unit)? = null,
)
