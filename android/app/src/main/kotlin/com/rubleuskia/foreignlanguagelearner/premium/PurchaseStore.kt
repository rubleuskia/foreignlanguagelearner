package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import kotlinx.coroutines.flow.Flow
import java.io.IOException

enum class PremiumPeriod { MONTH, YEAR }

/** One way to pay for Premium: a base plan of the subscription with the best offer Google Play has for this buyer. */
data class PremiumPlan(
    val productId: String,
    /** Google's reference to the base plan and offer; it goes back to Google with the purchase. */
    val offerToken: String,
    val period: PremiumPeriod,
    /** Formatted by Google Play for the buyer's country. */
    val price: String,
    /** A yearly price divided by 12, for comparison with the monthly plan. */
    val monthlyPrice: String? = null,
    /** Free days offered to this buyer; null when there is no trial or it was already used. */
    val trialDays: Int? = null,
)

/** A subscription of the Google account on this device. The backend asks Google about it and decides what it gives. */
data class StorePurchase(
    val productId: String,
    /** The app account the purchase was made for; null when it was made in Google Play, outside the app. */
    val accountId: String?,
    val token: String,
    /** Not paid yet: Google Play is waiting for the money or for a parent's approval. */
    val pending: Boolean = false,
    /** The backend acknowledges a purchase to Google after granting it, so this one has not reached it yet. */
    val unfinished: Boolean = false,
)

sealed interface PurchaseOutcome {
    /** Paid or waiting for the payment, see [StorePurchase.pending]. */
    data class Bought(val purchases: List<StorePurchase>) : PurchaseOutcome

    data object Cancelled : PurchaseOutcome
}

/** Google Play did not answer: no Play Store on the device, no Google account in it, no network. */
class StoreUnavailableException(message: String) : IOException(message)

/** The only place where the app talks to Google Play. Tests and the Debug fixture replace it. */
interface PurchaseStore {
    /** Purchases that change while the app runs outside of [buy], for example an approved pending one. */
    val updates: Flow<StorePurchase>

    @Throws(StoreUnavailableException::class)
    suspend fun plans(products: List<String>): List<PremiumPlan>

    /** Shows Google's payment sheet over [activity] and waits for its result. */
    @Throws(StoreUnavailableException::class)
    suspend fun buy(activity: Activity, plan: PremiumPlan, accountId: String): PurchaseOutcome

    /** Current subscriptions of the Google account, pending ones included. */
    @Throws(StoreUnavailableException::class)
    suspend fun owned(): List<StorePurchase>
}
