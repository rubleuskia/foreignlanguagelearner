package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import kotlinx.coroutines.flow.MutableSharedFlow
import java.util.UUID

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
                PremiumPlan(it, "yearly", PremiumPeriod.YEAR, "$39.99", "$3.33", trialDays = 7),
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

/** An account with every free own book used; a confirmed purchase gives it Premium. */
class FakePremiumBackend : PremiumBackend {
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
    val claimed = ArrayList<UUID>()

    override suspend fun account(): String? = TEST_ACCOUNT.takeIf { signedIn }

    override suspend fun allowance(): LibraryAllowance? {
        unreachable?.let { throw it }
        return if (operator) null else library()
    }

    private fun library() = LibraryAllowance(
        premium = premium,
        premiumExpiresAt = if (premium) 2_000_000_000 else null,
        catalogBooks = LibraryAllowance.Shelf(3, 3, 0),
        personalBooks = LibraryAllowance.Shelf(3, 3, 0),
        modelRequests = LibraryAllowance.Shelf(100, 12, 88),
        purchases = if (onSale) LibraryAllowance.Offer(TEST_ACCOUNT, listOf(TEST_PRODUCT)) else null,
    )

    override suspend fun activate(purchaseToken: String): LibraryAllowance {
        activated += purchaseToken
        failure?.let { throw it }
        premium = paid
        return library()
    }

    override suspend fun claimPersonalBook(id: UUID) {
        if (!premium) throw LibraryLimitException(LibraryLimit.PERSONAL_BOOKS)
        claimed += id
    }
}
