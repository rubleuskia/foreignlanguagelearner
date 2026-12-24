package com.rubleuskia.foreignlanguagelearner.ui.premium

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.premium.PremiumModel
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPlan
import com.rubleuskia.foreignlanguagelearner.premium.PremiumState
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The Premium screen over the process-wide [PremiumModel], and the recovery of missed purchases for the app shell. */
@HiltViewModel
class PremiumViewModel @Inject constructor(
    private val model: PremiumModel,
    val account: AccountModel,
) : ViewModel() {
    val state: StateFlow<PremiumState> = model.state
    private var loading: Job? = null

    fun load() {
        loading?.cancel()
        loading = viewModelScope.launch { model.load() }
    }

    fun recover() {
        viewModelScope.launch { model.recover() }
    }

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
)
