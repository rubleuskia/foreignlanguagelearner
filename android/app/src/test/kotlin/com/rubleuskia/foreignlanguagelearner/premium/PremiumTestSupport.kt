package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import com.rubleuskia.foreignlanguagelearner.core.premium.ModelRequests
import com.rubleuskia.foreignlanguagelearner.core.premium.PlanLimits
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf

const val TEST_ACCOUNT = "account"
const val TEST_PRODUCT = "premium"

/** The numbers of the plans as the backend sends them by default (`PlanLimits` in `OperatorContracts.cs`). */
val testLimits = PlanLimits(
    trialRequests = 100,
    premiumRequests = 5000,
    questionsPerDay = 30,
    pageSentencesPerRequest = 3,
    alignmentHours = 20,
    alignmentsPerDay = 10,
    storageGigabytes = 10,
    downloadGigabytesPerDay = 5,
)

/** Seven and a half of the twenty hours, 3.4 of the 10 GB. */
val testUsage = CloudAlignmentUsage(
    audioSeconds = CloudAlignmentUsage.Used(limit = 72_000, used = 27_000),
    jobsToday = CloudAlignmentUsage.Used(limit = 10, used = 1),
    storageBytes = CloudAlignmentUsage.Used(limit = 10_000_000_000, used = 3_400_000_000),
    hoursResetAt = 2_000_000_000,
)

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

    /** The answer about the hours and the storage; null while that route fails. */
    var usage: CloudAlignmentUsage? = testUsage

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
        modelRequests = if (premium) ModelRequests(5000, 40, 4960) else ModelRequests(100, 12, 88),
        limits = testLimits,
        purchases = if (onSale) LibraryAllowance.Offer(TEST_ACCOUNT, listOf(TEST_PRODUCT)) else null,
    )

    override suspend fun activate(purchaseToken: String): LibraryAllowance {
        activated += purchaseToken
        failure?.let { throw it }
        premium = paid
        return library()
    }

    /** How many times the usage was asked for. */
    var usageAsked = 0

    override suspend fun usage(): CloudAlignmentUsage {
        usageAsked += 1
        return usage ?: throw java.io.IOException("No usage")
    }
}

/** The gate of an account with Premium. */
fun premiumGate(): PersonalBookGate = FakePremiumBackend().apply { premium = true }.let { PersonalBookGate(it, it) }
