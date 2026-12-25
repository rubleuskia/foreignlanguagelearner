package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.PremiumMessage
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPeriod
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPlan
import com.rubleuskia.foreignlanguagelearner.premium.PremiumState
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountControls
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountCopy
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountDialogs
import com.rubleuskia.foreignlanguagelearner.ui.account.rememberAccountActions
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage

/**
 * Used free limits of the signed-in account, what Premium adds and, when the backend sells it, the subscription
 * (`PremiumView` on iOS). [limit] is set when a limit stopped the learner; [catalogBook] is the catalog id of the book
 * that did not open because Premium has ended.
 */
@Composable
fun PremiumScreen(
    limit: LibraryLimit? = null,
    catalogBook: String? = null,
    viewModel: PremiumViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val account by viewModel.account.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val uriHandler = LocalUriHandler.current
    val packageName = LocalContext.current.packageName
    LaunchedEffect(account.profile.id) { viewModel.load() }
    PremiumContent(
        state = state,
        limit = limit,
        actions = PremiumActions(
            buy = { plan -> activity?.let { viewModel.buy(it, plan) } },
            reload = viewModel::load,
            restore = viewModel::restore,
            retry = viewModel::retry,
            manage = { uriHandler.openUri(manageSubscriptionUrl(it, packageName)) },
            keepBook = catalogBook?.let { id -> { viewModel.keepCatalogBook(id) } },
        ),
        signIn = {
            if (account.profile.isGuest) {
                val actions = rememberAccountActions(viewModel.account)
                AccountControls(account, actions, compact = true)
                AccountCopy(account)
                AccountDialogs(account, actions)
            }
        },
    )
}

/** The page of one subscription in Google Play, the address Google documents for apps. */
internal fun manageSubscriptionUrl(productId: String, packageName: String): String =
    "$SUBSCRIPTIONS_URL?sku=$productId&package=$packageName"

/** All subscriptions of the Google account. */
internal const val SUBSCRIPTIONS_URL = "https://play.google.com/store/account/subscriptions"

@Composable
fun PremiumContent(
    state: PremiumState,
    limit: LibraryLimit?,
    actions: PremiumActions,
    signIn: @Composable () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("premium.screen"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("premium.busy"))
        if (limit != null && !state.premium) {
            Text(
                localizedMessage(limit.userMessage).orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("premium.limit"),
            )
            if (limit.closesBook) ClosedBookSection(state, limit, actions)
        }
        if (!state.signedIn) signIn()
        val allowance = state.allowance
        if (state.premium && allowance != null) {
            ActiveSection(allowance, state, actions)
        } else if (allowance != null) {
            UsedSection(allowance)
        } else if (state.loading) {
            // Without a title: whether these are the free limits or Premium is what the page is waiting for.
            InlineProgress(stringResource(R.string.loading), Modifier.testTag("premium.loading"))
        }
        OfferSection(state, actions)
        PremiumSection(stringResource(R.string.free)) {
            Text(stringResource(R.string.n_3_catalog_books_and_3_own_books_for_all_time_books_you))
            Text(stringResource(R.string.n_100_contextual_translations_explanations_and_questions_for))
            Text(stringResource(R.string.of_these_up_to_30_questions_about_sentences_a_day))
            Text(stringResource(R.string.the_reader_dictionary_practice_and_on_device_translation))
        }
    }
}

/** Under the reason a catalog book did not open: nothing is lost, and a free place keeps the book without Premium. */
@Composable
private fun ClosedBookSection(state: PremiumState, limit: LibraryLimit, actions: PremiumActions) {
    Text(
        stringResource(R.string.your_reading_progress_and_words_are_kept),
        modifier = Modifier.testTag("premium.kept"),
    )
    val keep = actions.keepBook
    if (keep != null && limit == LibraryLimit.PREMIUM_ENDED && state.hasFreeCatalogPlace) {
        OutlinedButton(onClick = keep, enabled = !state.busy, modifier = Modifier.testTag("premium.keep")) {
            Text(stringResource(R.string.keep_this_book_for_free))
        }
    }
}

@Composable
private fun ActiveSection(allowance: LibraryAllowance, state: PremiumState, actions: PremiumActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.testTag("premium.active"), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Verified, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(
                stringResource(R.string.premium_is_active),
                Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        allowance.premiumExpiresAt?.let { DateRow(R.string.paid_until, it) }
        allowance.modelRequests?.let { ShelfRow(R.string.contextual_translations_this_month, it) }
        state.managedProduct?.let { product ->
            OutlinedButton(onClick = { actions.manage(product) }, modifier = Modifier.testTag("premium.manage")) {
                Text(stringResource(R.string.manage_subscription))
            }
        }
    }
}

@Composable
private fun UsedSection(allowance: LibraryAllowance) {
    PremiumSection(stringResource(R.string.free_limits_used)) {
        ShelfRow(R.string.catalog_books, allowance.catalogBooks)
        ShelfRow(R.string.own_books, allowance.personalBooks)
        allowance.modelRequests?.let { ShelfRow(R.string.contextual_translations, it) }
    }
}

@Composable
private fun OfferSection(state: PremiumState, actions: PremiumActions) {
    PremiumSection(PREMIUM) {
        Text(stringResource(R.string.the_whole_catalog_any_number_of_own_books_and_20_hours_of))
        Text(stringResource(R.string.n_5000_contextual_translations_explanations_and_questions_a))
        Text(stringResource(R.string.of_these_up_to_30_questions_about_sentences_a_day))
        val offered = state.onSale && !state.premium
        if (offered) {
            for (plan in state.plans) PlanButton(plan, enabled = !state.busy) { actions.buy(plan) }
            TextButton(
                onClick = actions.restore,
                enabled = !state.busy,
                modifier = Modifier.testTag("premium.restore"),
            ) { Text(stringResource(R.string.restore_purchases)) }
        }
        state.message?.let { message ->
            Text(
                when (message) {
                    is PremiumMessage.Text -> stringResource(message.id)
                    is PremiumMessage.Failure -> localizedMessage(message.message).orEmpty()
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.testTag("premium.message"),
            )
        }
        if (state.loadFailed) {
            TextButton(onClick = actions.reload, modifier = Modifier.testTag("premium.reload")) {
                Text(stringResource(R.string.try_again))
            }
        }
        if (state.unconfirmed) {
            TextButton(
                onClick = actions.retry,
                enabled = !state.busy,
                modifier = Modifier.testTag("premium.retry"),
            ) { Text(stringResource(R.string.check_the_purchase_again)) }
        }
        if (offered) {
            Footnote(R.string.android_subscription_renewal)
        } else if (state.allowance != null && !state.premium) {
            Footnote(R.string.premium_is_not_on_sale_yet)
        }
    }
}

@Composable
private fun PlanButton(plan: PremiumPlan, enabled: Boolean, onClick: () -> Unit) {
    val yearly = plan.period == PremiumPeriod.YEAR
    val label: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val price = stringResource(if (yearly) R.string.a_year else R.string.a_month, plan.price)
            Text(price)
            val details = listOfNotNull(
                plan.trialDays?.let { stringResource(R.string.first_d_days_free_then, it, price) },
                plan.monthlyPrice?.let { stringResource(R.string.a_month, it) },
            )
            if (details.isNotEmpty()) {
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    val modifier = Modifier.fillMaxWidth()
    if (yearly) {
        Button(onClick, modifier.testTag("premium.buy.yearly"), enabled) { label() }
    } else {
        OutlinedButton(onClick, modifier.testTag("premium.buy.monthly"), enabled) { label() }
    }
}
