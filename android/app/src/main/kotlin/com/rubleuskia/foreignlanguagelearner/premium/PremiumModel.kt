package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import androidx.annotation.StringRes
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.PurchaseProblem
import com.rubleuskia.foreignlanguagelearner.network.cloud.PurchaseProblemException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the Premium screen says about the last action. */
sealed interface PremiumMessage {
    data class Text(@StringRes val id: Int) : PremiumMessage

    data class Failure(val message: LocalizableMessage) : PremiumMessage
}

data class PremiumState(
    val signedIn: Boolean = false,
    val allowance: LibraryAllowance? = null,
    /** The backend has not answered about the account yet: the first request after a pause takes seconds. */
    val loading: Boolean = false,
    val plans: List<PremiumPlan> = emptyList(),
    val busy: Boolean = false,
    /** Paid, but the backend has not confirmed it yet. */
    val unconfirmed: Boolean = false,
    val message: PremiumMessage? = null,
    /** The limits or the prices did not load; the learner can ask for them again. */
    val loadFailed: Boolean = false,
    /** The subscription Google Play manages for this Google account; Premium bought on an iPhone has none here. */
    val managedProduct: String? = null,
    /** The synchronization hours and the cloud storage used; null until the backend said, and when it did not. */
    val usage: CloudAlignmentUsage? = null,
) {
    val premium: Boolean get() = allowance?.premium == true

    /** Purchases are configured on the backend. */
    val onSale: Boolean get() = allowance?.purchases != null
}

/**
 * Buying Premium. Google Play takes the money, the backend decides what the account may do: the app never unlocks
 * anything itself. One instance for the process; a purchase goes on when its screen is closed.
 */
class PremiumModel(
    private val store: PurchaseStore,
    private val backend: PremiumBackend,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PremiumState())
    val state: StateFlow<PremiumState> = _state.asStateFlow()
    private var listener: Job? = null

    /** Purchases that need no report from this account, so that returning to the app does not repeat the question. */
    private val settled = HashSet<Pair<String, String>>()

    /** Loads the account's limits and, when Premium is on sale, the prices. */
    suspend fun load() {
        if (_state.value.busy) return
        val signedIn = backend.account() != null
        _state.value = PremiumState(signedIn = signedIn, loading = signedIn)
        if (!signedIn) return
        var loaded = false
        attempt { loaded = loadOffer() }
        _state.update { it.copy(loading = false, loadFailed = !loaded) }
        loadUsage()
    }

    /**
     * The hours and the storage used, again after a book was deleted from the cloud. The page is complete without
     * them: no answer leaves the lines out and is no failure of the page.
     */
    suspend fun loadUsage() {
        // An operator has no limits and no usage.
        if (_state.value.allowance == null) return
        quietly {
            val usage = backend.usage()
            _state.update { it.copy(usage = usage) }
        }
    }

    /** Only what the account may do, for the row in Settings; without an answer the last one stays. */
    suspend fun refresh() {
        val signedIn = backend.account() != null
        val allowance = try {
            if (signedIn) backend.allowance() else null
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            return
        }
        _state.update { it.copy(signedIn = signedIn, allowance = allowance) }
    }

    /** False when Premium is on sale but the store returned no prices. */
    private suspend fun loadOffer(): Boolean {
        val allowance = backend.allowance()
        _state.update { it.copy(allowance = allowance, loading = false) }
        val offer = allowance?.purchases ?: return true
        if (allowance.premium) {
            showManaged()
            return true
        }
        val plans = store.plans(offer.products).sortedByDescending { it.period }
        _state.update { it.copy(plans = plans) }
        if (plans.isEmpty()) show(R.string.android_google_play_unavailable)
        return plans.isNotEmpty()
    }

    /**
     * When the app comes to the screen: reports purchases the backend may have missed, for example one interrupted by
     * a lost connection. Silent, because the learner asked for nothing.
     */
    suspend fun recover() {
        listen()
        val account = backend.account() ?: return
        quietly {
            val owned = store.owned().filter { !it.pending && account to it.token !in settled }
            if (owned.isEmpty()) return@quietly
            val current = backend.allowance()
            val offer = current?.purchases ?: return@quietly
            for (purchase in owned) {
                val needed = purchase.belongsTo(offer) && (purchase.unfinished || !current.premium)
                if (!needed || quietly { activate(purchase) }) settled += account to purchase.token
            }
        }
    }

    fun buy(activity: Activity, plan: PremiumPlan) {
        scope.launch { buyNow(activity, plan) }
    }

    suspend fun buyNow(activity: Activity, plan: PremiumPlan) {
        if (!_state.value.premium) {
            action { offer ->
                when (val outcome = store.buy(activity, plan, offer.accountId)) {
                    is PurchaseOutcome.Bought -> confirm(outcome.purchases, offer)
                    PurchaseOutcome.Cancelled -> Unit
                }
            }
        }
    }

    fun restore() {
        scope.launch { restoreNow() }
    }

    suspend fun restoreNow() = action { offer ->
        confirm(store.owned(), offer)
        if (!_state.value.premium && _state.value.message == null) show(R.string.android_no_active_premium)
    }

    /** Repeats the confirmation of a paid purchase. */
    fun retry() {
        scope.launch { retryNow() }
    }

    suspend fun retryNow() = action { offer -> confirm(store.owned(), offer) }

    private suspend fun confirm(purchases: List<StorePurchase>, offer: LibraryAllowance.Offer) {
        _state.update { it.copy(unconfirmed = false) }
        for (purchase in purchases) {
            if (purchase.pending) {
                show(R.string.the_purchase_is_waiting_for_approval_premium_turns_on_after)
                continue
            }
            try {
                if (!purchase.belongsTo(offer)) throw PurchaseProblemException(PurchaseProblem.OTHER_ACCOUNT)
                activate(purchase)
            } catch (error: CancellationException) {
                throw error
            } catch (error: PurchaseProblemException) {
                show(
                    when (error.problem) {
                        PurchaseProblem.OTHER_ACCOUNT -> R.string.this_subscription_was_bought_for_another_account_sign_in
                        PurchaseProblem.REJECTED -> R.string.android_google_play_did_not_confirm
                    },
                )
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
                _state.update { it.copy(unconfirmed = true) }
                show(R.string.the_purchase_is_paid_but_not_confirmed_yet_you_will_not_be)
            }
        }
        clearWhenPremium()
    }

    /** The backend also refuses a purchase of another account; one made outside the app only the backend can place. */
    private fun StorePurchase.belongsTo(offer: LibraryAllowance.Offer): Boolean =
        accountId == null || accountId == offer.accountId

    private suspend fun activate(purchase: StorePurchase) {
        val allowance = backend.activate(purchase.token)
        _state.update {
            it.copy(allowance = allowance, managedProduct = purchase.productId.takeIf { allowance.premium })
        }
    }

    private suspend fun showManaged() = quietly {
        val product = store.owned().firstOrNull { !it.pending }?.productId
        _state.update { it.copy(managedProduct = product) }
    }

    private fun listen() {
        if (listener != null) return
        listener = scope.launch { store.updates.collect { update(it) } }
    }

    /** A purchase of another account, or one the backend refused now, comes back with the next [recover]. */
    private suspend fun update(purchase: StorePurchase) {
        if (purchase.pending || backend.account() == null) return
        quietly {
            val offer = backend.allowance()?.purchases ?: return@quietly
            if (purchase.belongsTo(offer)) activate(purchase)
        }
        clearWhenPremium()
    }

    private fun clearWhenPremium() = _state.update {
        if (it.premium) it.copy(message = null, unconfirmed = false) else it
    }

    private fun show(@StringRes id: Int) = _state.update { it.copy(message = PremiumMessage.Text(id)) }

    /**
     * An action about a purchase, only while Premium is on sale. One at a time; its failure is the message of the page.
     */
    private suspend fun action(block: suspend (LibraryAllowance.Offer) -> Unit) {
        val offer = _state.value.allowance?.purchases ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        try {
            attempt { block(offer) }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("SwallowedException") error: StoreUnavailableException) {
            show(R.string.android_google_play_unavailable)
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(message = PremiumMessage.Failure(error.localizableMessage)) }
        }
    }

    /** True when [block] finished. */
    private suspend fun quietly(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (error: CancellationException) {
        throw error
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
        false
    }
}
