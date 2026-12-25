package com.rubleuskia.foreignlanguagelearner.fixtures

import android.app.Activity
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPeriod
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPlan
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseOutcome
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.StorePurchase
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/*
 * Stand-ins for Google Play and the account backend, compiled into Debug builds only (`PremiumUIFixture` on iOS).
 * They answer only while a UI test runs: `book-limit` is a free account with every own book used and Premium not on
 * sale, `premium` the same account with a store that sells it. Without Premium both are also stopped before choosing
 * files to synchronize. Other UI tests import as a guest without a backend.
 */

private const val ACCOUNT = "5f0c2f0e-7a53-4a5e-9f0e-1d2c3b4a5968"
private const val PRODUCT = "premium"
private const val TOKEN = "fixture-token"
private const val PAID_UNTIL = 2_000_000_000L
private const val FREE_BOOKS = 3
private const val FREE_REQUESTS = 100
private const val USED_REQUESTS = 12
private const val PREMIUM_REQUESTS = 5000
private const val TRIAL_DAYS = 7

private val onSale: Boolean get() = UiTestFixtures.isUiTesting && UiTestFixtures.PREMIUM in UiTestFixtures.active
private val limited: Boolean get() = onSale || UiTestFixtures.isUiTesting && UiTestFixtures.BOOK_LIMIT in UiTestFixtures.active

class FixturePurchaseStore(private val play: PurchaseStore) : PurchaseStore {
    override val updates: Flow<StorePurchase> get() = play.updates

    override suspend fun plans(products: List<String>): List<PremiumPlan> = if (!onSale) {
        play.plans(products)
    } else {
        listOf(
            PremiumPlan(PRODUCT, "monthly", PremiumPeriod.MONTH, "$5.99"),
            PremiumPlan(PRODUCT, "yearly", PremiumPeriod.YEAR, "$39.99", "$3.33", TRIAL_DAYS),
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

    override suspend fun claimPersonalBook(id: UUID) {
        when {
            limited -> if (!premium) throw LibraryLimitException(LibraryLimit.PERSONAL_BOOKS)
            !UiTestFixtures.isUiTesting -> account.claimPersonalBook(id)
        }
    }

    private fun fixture() = LibraryAllowance(
        premium = premium,
        premiumExpiresAt = if (premium) PAID_UNTIL else null,
        catalogBooks = LibraryAllowance.Shelf(FREE_BOOKS, 1, 2),
        personalBooks = LibraryAllowance.Shelf(FREE_BOOKS, FREE_BOOKS, 0),
        modelRequests = if (premium) {
            LibraryAllowance.Shelf(PREMIUM_REQUESTS, 0, PREMIUM_REQUESTS)
        } else {
            LibraryAllowance.Shelf(FREE_REQUESTS, USED_REQUESTS, FREE_REQUESTS - USED_REQUESTS)
        },
        purchases = if (onSale) LibraryAllowance.Offer(ACCOUNT, listOf(PRODUCT)) else null,
    )
}
