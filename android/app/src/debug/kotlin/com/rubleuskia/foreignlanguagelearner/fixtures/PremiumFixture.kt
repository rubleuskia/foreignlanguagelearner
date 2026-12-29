package com.rubleuskia.foreignlanguagelearner.fixtures

import android.app.Activity
import com.rubleuskia.foreignlanguagelearner.core.premium.ModelRequests
import com.rubleuskia.foreignlanguagelearner.core.premium.PlanLimits
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPeriod
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPlan
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseOutcome
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.StorePurchase
import kotlinx.coroutines.flow.Flow

/*
 * Stand-ins for Google Play and the account backend, compiled into Debug builds only (`PremiumUIFixture` on iOS).
 * They answer only while a UI test runs: `book-limit` is an account without Premium, which is not on
 * sale, `premium` the same account with a store that sells it. `premium-ended` with one of them: Premium has ended,
 * and a book of the library is a catalog book that came with it. Other UI tests import as an operator.
 */

private const val ACCOUNT = "5f0c2f0e-7a53-4a5e-9f0e-1d2c3b4a5968"
private const val PRODUCT = "premium"
private const val TOKEN = "fixture-token"
private const val PAID_UNTIL = 2_000_000_000L
private const val FREE_REQUESTS = 100
private const val USED_REQUESTS = 12
private const val PREMIUM_REQUESTS = 5000
private const val BYTES_PER_GIGABYTE = 1_000_000_000L
private const val SECONDS_PER_HOUR = 3600L

/** The numbers the backend sends by default (`PlanLimits` in `OperatorContracts.cs`). */
private val limits = PlanLimits(
    trialRequests = FREE_REQUESTS,
    premiumRequests = PREMIUM_REQUESTS,
    questionsPerDay = 30,
    pageSentencesPerRequest = 3,
    alignmentHours = 20,
    alignmentsPerDay = 10,
    storageGigabytes = 10,
    downloadGigabytesPerDay = 5,
)

private val ended: Boolean get() = UiTestFixtures.isUiTesting && UiTestFixtures.PREMIUM_ENDED in UiTestFixtures.active
private val onSale: Boolean get() = UiTestFixtures.isUiTesting && UiTestFixtures.PREMIUM in UiTestFixtures.active
private val limited: Boolean get() = onSale || UiTestFixtures.isUiTesting && UiTestFixtures.BOOK_LIMIT in UiTestFixtures.active

class FixturePurchaseStore(private val play: PurchaseStore) : PurchaseStore {
    override val updates: Flow<StorePurchase> get() = play.updates

    override suspend fun plans(products: List<String>): List<PremiumPlan> = if (!onSale) {
        play.plans(products)
    } else {
        listOf(
            PremiumPlan(PRODUCT, "monthly", PremiumPeriod.MONTH, "$5.99"),
            PremiumPlan(PRODUCT, "yearly", PremiumPeriod.YEAR, "$39.99", "$3.33"),
        )
    }

    override suspend fun buy(activity: Activity, plan: PremiumPlan, accountId: String): PurchaseOutcome = if (!onSale) {
        play.buy(activity, plan, accountId)
    } else {
        PurchaseOutcome.Bought(listOf(StorePurchase(PRODUCT, accountId, TOKEN, unfinished = true)))
    }

    override suspend fun owned(): List<StorePurchase> = if (UiTestFixtures.isUiTesting) emptyList() else play.owned()
}

class FixturePremiumBackend(private val account: PremiumBackend) : PremiumBackend {
    private var premium = false

    override suspend fun account(): String? = if (UiTestFixtures.isUiTesting) ACCOUNT else account.account()

    override suspend fun allowance(): LibraryAllowance? = when {
        limited -> fixture()
        UiTestFixtures.isUiTesting -> null
        else -> account.allowance()
    }

    override suspend fun activate(purchaseToken: String): LibraryAllowance {
        if (!onSale) return account.activate(purchaseToken)
        premium = true
        return fixture()
    }

    /** Nothing synchronized and nothing kept in the cloud. */
    override suspend fun usage(): CloudAlignmentUsage = if (!UiTestFixtures.isUiTesting) {
        account.usage()
    } else {
        CloudAlignmentUsage(
            audioSeconds = CloudAlignmentUsage.Used(limits.alignmentHours * SECONDS_PER_HOUR, 0),
            jobsToday = CloudAlignmentUsage.Used(limits.alignmentsPerDay.toLong(), 0),
            storageBytes = CloudAlignmentUsage.Used(limits.storageGigabytes * BYTES_PER_GIGABYTE, 0),
            hoursResetAt = PAID_UNTIL,
        )
    }

    /** The catalog books of the fixtures are free for everyone, except the one of `premium-ended`. */
    private fun freeCatalogBooks(): List<String> =
        UiTestFixtures.builtinBooks.map { it.id }.filter { !ended || it != UiTestFixtures.PREMIUM_ENDED_BOOK }

    private fun fixture() = LibraryAllowance(
        premium = premium,
        premiumExpiresAt = if (premium) PAID_UNTIL else null,
        freeCatalogBooks = freeCatalogBooks(),
        modelRequests = if (premium) {
            ModelRequests(PREMIUM_REQUESTS, 0, PREMIUM_REQUESTS)
        } else {
            ModelRequests(FREE_REQUESTS, USED_REQUESTS, FREE_REQUESTS - USED_REQUESTS)
        },
        limits = limits,
        purchases = if (onSale) LibraryAllowance.Offer(ACCOUNT, listOf(PRODUCT)) else null,
    )
}
