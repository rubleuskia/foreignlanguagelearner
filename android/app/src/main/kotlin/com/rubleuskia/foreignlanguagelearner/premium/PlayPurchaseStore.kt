package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Google Play through the Play Billing Library. It never acknowledges a purchase: the backend does, after granting it. */
class PlayPurchaseStore(context: Context) : PurchaseStore {
    private val changes = MutableSharedFlow<StorePurchase>(
        extraBufferCapacity = UPDATES_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val updates: SharedFlow<StorePurchase> = changes

    /** The payment sheet on screen; Google reports its result to the listener of the client. */
    @Volatile
    private var sheet: CompletableDeferred<Pair<BillingResult, List<Purchase>>>? = null
    private val connecting = Mutex()

    @Volatile
    private var details: Map<String, ProductDetails> = emptyMap()

    private val client: BillingClient by lazy {
        BillingClient.newBuilder(context)
            .setListener { result, purchases ->
                val found = purchases.orEmpty()
                // Without a sheet of ours this is a change made elsewhere, for example an approved pending purchase.
                if (sheet?.complete(result to found) != true) found.mapNotNull(::purchase).forEach(changes::tryEmit)
            }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
    }

    override suspend fun plans(products: List<String>): List<PremiumPlan> {
        connect()
        val request = QueryProductDetailsParams.newBuilder().setProductList(
            products.map { id ->
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(id).setProductType(BillingClient.ProductType.SUBS).build()
            },
        ).build()
        val answer = CompletableDeferred<Pair<BillingResult, List<ProductDetails>>>()
        client.queryProductDetailsAsync(request) { result, found ->
            answer.complete(result to found.productDetailsList)
        }
        val (result, found) = answer.await()
        result.require()
        details = found.associateBy { it.productId }
        return found.flatMap { PlayPlans.of(it.productId, offers(it)) }
    }

    override suspend fun buy(activity: Activity, plan: PremiumPlan, accountId: String): PurchaseOutcome {
        connect()
        val product = details[plan.productId] ?: throw StoreUnavailableException("No details of ${plan.productId}")
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(product).setOfferToken(plan.offerToken).build(),
                ),
            )
            .setObfuscatedAccountId(accountId)
            .build()
        val answer = CompletableDeferred<Pair<BillingResult, List<Purchase>>>()
        sheet = answer
        val (result, purchases) = try {
            val launched = withContext(Dispatchers.Main) { client.launchBillingFlow(activity, params) }
            if (launched.responseCode == BillingResponseCode.OK) answer.await() else launched to emptyList()
        } finally {
            sheet = null
        }
        return when (result.responseCode) {
            BillingResponseCode.USER_CANCELED -> PurchaseOutcome.Cancelled
            // Bought before on this Google account, and the backend may not know it yet.
            BillingResponseCode.ITEM_ALREADY_OWNED -> PurchaseOutcome.Bought(owned())
            else -> {
                result.require()
                PurchaseOutcome.Bought(purchases.mapNotNull(::purchase))
            }
        }
    }

    override suspend fun owned(): List<StorePurchase> {
        connect()
        val request = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        val answer = CompletableDeferred<Pair<BillingResult, List<Purchase>>>()
        client.queryPurchasesAsync(request) { result, purchases -> answer.complete(result to purchases) }
        val (result, purchases) = answer.await()
        result.require()
        return purchases.mapNotNull(::purchase)
    }

    /** The first connection; the library restores a lost one by itself. */
    private suspend fun connect() = connecting.withLock {
        if (client.isReady) return@withLock
        val answer = CompletableDeferred<BillingResult>()
        client.startConnection(
            object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    answer.complete(result)
                }

                override fun onBillingServiceDisconnected() {
                    answer.completeExceptionally(StoreUnavailableException("Google Play disconnected"))
                }
            },
        )
        answer.await().require()
    }

    private fun BillingResult.require() {
        if (responseCode != BillingResponseCode.OK) {
            throw StoreUnavailableException("Google Play answered $responseCode: $debugMessage")
        }
    }

    private fun offers(product: ProductDetails): List<PlayOffer> = product.subscriptionOfferDetails.orEmpty().map { offer ->
        PlayOffer(
            basePlanId = offer.basePlanId,
            token = offer.offerToken,
            phases = offer.pricingPhases.pricingPhaseList.map {
                PlayOffer.Phase(it.priceAmountMicros, it.priceCurrencyCode, it.formattedPrice, it.billingPeriod)
            },
        )
    }

    private fun purchase(value: Purchase): StorePurchase? {
        val product = value.productsList.firstOrNull()?.productId ?: return null
        if (value.isSuspended || value.purchaseState == Purchase.PurchaseState.UNSPECIFIED_STATE) return null
        return StorePurchase(
            productId = product,
            accountId = value.accountIdentifiers?.obfuscatedAccountId?.takeIf { it.isNotEmpty() },
            token = value.purchaseToken,
            pending = value.purchaseState == Purchase.PurchaseState.PENDING,
            unfinished = !value.isAcknowledged,
        )
    }

    private companion object {
        const val UPDATES_BUFFER = 16
    }
}
