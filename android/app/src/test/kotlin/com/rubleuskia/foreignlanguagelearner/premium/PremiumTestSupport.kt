package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf

const val TEST_ACCOUNT = "account"
const val TEST_PRODUCT = "premium"

fun testPurchase(
    token: String,
    account: String? = TEST_ACCOUNT,
    pending: Boolean = false,
    unfinished: Boolean = true,
) = StorePurchase(TEST_PRODUCT, account, token, pending, unfinished)

/** Google Play without Google: sells the two plans and reports what the test puts into it. */
class FakePurchaseStore : PurchaseStore {
    override val updates = MutableSharedFlow<StorePurchase>()
    var outcome: Result<PurchaseOutcome> = Result.success(PurchaseOutcome.Cancelled)
    var current: List<StorePurchase> = emptyList()
    var failure: StoreUnavailableException? = null
    val boughtFor = ArrayList<String>()

    override suspend fun plans(products: List<String>): List<PremiumPlan> {
        failure?.let { throw it }
        return products.flatMap {
            listOf(
                PremiumPlan(it, "monthly", PremiumPeriod.MONTH, "$5.99"),
                PremiumPlan(it, "yearly", PremiumPeriod.YEAR, "$39.99", "$3.33"),
            )
        }
    }

    override suspend fun buy(activity: Activity, plan: PremiumPlan, accountId: String): PurchaseOutcome {
        boughtFor += accountId
        return outcome.getOrThrow()
    }

    override suspend fun owned(): List<StorePurchase> {
        failure?.let { throw it }
        return current
    }
}

/** An account without Premium; a confirmed purchase gives it. Also what the device knows about it. */
class FakePremiumBackend :
    PremiumBackend,
    KnownPremium {
    var signedIn = true
    var premium = false
    var onSale = true
    var failure: Exception? = null

    /** An operator has no limits: the backend reports no allowance. */
    var operator = false

    /** Set while the backend cannot be reached. */
    var unreachable: Exception? = null

    /** What a purchase gives, as Google reports it to the backend. */
    var paid = true
    val activated = ArrayList<String>()

    /** The catalog books that are free for everyone. */
    val free = ArrayList<String>()

    /** What the last answer left on the device; null while there was none. */
    var known: Boolean? = null

    /** How many times the allowance was asked for. */
    var asked = 0

    override fun states(): Flow<Boolean?> = flowOf(known)

    override suspend fun account(): String? = TEST_ACCOUNT.takeIf { signedIn }

    override suspend fun allowance(): LibraryAllowance? {
        asked += 1
        unreachable?.let { throw it }
        return if (operator) null else library()
    }

    private fun library() = LibraryAllowance(
        premium = premium,
        premiumExpiresAt = if (premium) 2_000_000_000 else null,
        freeCatalogBooks = free.toList(),
        modelRequests = LibraryAllowance.Shelf(100, 12, 88),
        purchases = if (onSale) LibraryAllowance.Offer(TEST_ACCOUNT, listOf(TEST_PRODUCT)) else null,
    )

    override suspend fun activate(purchaseToken: String): LibraryAllowance {
        activated += purchaseToken
        failure?.let { throw it }
        premium = paid
        return library()
    }
}

/** The gate of an account with Premium. */
fun premiumGate(): PersonalBookGate = FakePremiumBackend().apply { premium = true }.let { PersonalBookGate(it, it) }
