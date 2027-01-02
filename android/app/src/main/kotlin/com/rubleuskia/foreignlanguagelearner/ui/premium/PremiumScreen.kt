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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.rubleuskia.foreignlanguagelearner.core.premium.PlanLimits
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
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
import com.rubleuskia.foreignlanguagelearner.ui.cloud.CloudStorageSheet
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.update.ServedVersionOnly

/**
 * What the signed-in account has used, what Premium adds and, when the backend sells it, the subscription
 * (`PremiumView` on iOS). Every number of the plans is the server's (`library.limits`); while it is unknown the page
 * says the same without numbers. [limit] is set when a limit stopped the learner.
 */
@Composable
fun PremiumScreen(limit: LibraryLimit? = null) = ServedVersionOnly { PremiumPage(limit) }

@Composable
private fun PremiumPage(limit: LibraryLimit?, viewModel: PremiumViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val account by viewModel.account.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val uriHandler = LocalUriHandler.current
    val packageName = LocalContext.current.packageName
    var storage by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(account.profile.id) { viewModel.load() }
    if (storage) {
        CloudStorageSheet(onDismiss = {
            storage = false
            viewModel.reloadUsage()
        })
    }
    PremiumContent(
        state = state,
        limit = limit,
        actions = PremiumActions(
            buy = { plan -> activity?.let { viewModel.buy(it, plan) } },
            reload = viewModel::load,
            restore = viewModel::restore,
            retry = viewModel::retry,
            manage = { uriHandler.openUri(manageSubscriptionUrl(it, packageName)) },
            manageStorage = { storage = true },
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
            if (limit.closesBook) {
                Text(
                    stringResource(R.string.your_reading_progress_and_words_are_kept),
                    modifier = Modifier.testTag("premium.kept"),
                )
            }
        }
        if (!state.signedIn) signIn()
        val allowance = state.allowance
        // What the backend just said, else what the device kept of its last answer.
        val limits = allowance?.limits ?: LocalPremiumTerms.current.limits
        if (state.premium && allowance != null) {
            ActiveSection(allowance, state, actions)
        } else if (allowance != null) {
            UsedSection(allowance, state.usage, actions)
        } else if (state.loading) {
            // Without a title: whether these are the free limits or Premium is what the page is waiting for.
            InlineProgress(stringResource(R.string.loading), Modifier.testTag("premium.loading"))
        }
        OfferSection(state, limits, actions)
        PremiumSection(stringResource(R.string.free)) {
            Text(stringResource(R.string.the_books_of_the_catalog_marked_free))
            if (limits != null) {
                Text(
                    stringResource(
                        R.string.d_contextual_translations_explanations_and_questions_for,
                        limits.trialRequests,
                    ),
                )
            }
            Text(stringResource(R.string.the_reader_dictionary_practice_and_on_device_translation))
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
        allowance.modelRequests?.let {
            Text(
                stringResource(R.string.requests_this_month_d_of_d, it.used, it.limit),
                Modifier.testTag("premium.requests"),
            )
        }
        state.usage?.let { usage ->
            Text(
                stringResource(
                    R.string.synchronization_hours_this_month_of_d,
                    hours(usage.audioSeconds.used),
                    (usage.audioSeconds.limit / SECONDS_PER_HOUR).toInt(),
                ),
                Modifier.testTag("premium.hours"),
            )
            StorageLine(usage.storageBytes)
        }
        StorageButton(actions)
        state.managedProduct?.let { product ->
            OutlinedButton(onClick = { actions.manage(product) }, modifier = Modifier.testTag("premium.manage")) {
                Text(stringResource(R.string.manage_subscription))
            }
        }
    }
}

/**
 * Without Premium: the free requests, and the books the account still keeps in the cloud from a time with Premium,
 * which it can delete there.
 */
@Composable
private fun UsedSection(allowance: LibraryAllowance, usage: CloudAlignmentUsage?, actions: PremiumActions) {
    val stored = usage?.storageBytes?.takeIf { it.used > 0 }
    if (allowance.modelRequests == null && stored == null) return
    PremiumSection(stringResource(R.string.free_limits_used)) {
        allowance.modelRequests?.let {
            Text(stringResource(R.string.free_requests_d_of_d, it.used, it.limit), Modifier.testTag("premium.requests"))
        }
        if (stored != null) {
            StorageLine(stored)
            StorageButton(actions)
        }
    }
}

/** What Premium gives, in the server's numbers, and what a buyer is told before the purchase buttons. */
@Composable
private fun PlanTerms(limits: PlanLimits?) {
    if (limits == null) {
        Text(stringResource(R.string.the_whole_catalog_and_your_own_books))
        Footnote(R.string.catalog_books_open_while_premium_is_active_your_own_books)
        return
    }
    Text(stringResource(R.string.the_whole_catalog_any_number_of_own_books_and_d_hours_of, limits.alignmentHours))
    Text(
        stringResource(R.string.d_contextual_translations_explanations_and_questions_a_month, limits.premiumRequests),
    )
    Text(stringResource(R.string.up_to_d_gb_of_your_own_books_in_the_cloud, limits.storageGigabytes))
    Column(Modifier.testTag("premium.disclosures"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Footnote(R.string.catalog_books_open_while_premium_is_active_your_own_books)
        Footnote(
            stringResource(
                R.string.up_to_d_questions_a_day_and_d_gb_of_downloads_a_day,
                limits.questionsPerDay,
                limits.downloadGigabytesPerDay,
            ),
        )
        Footnote(
            stringResource(
                R.string.a_page_of_parallel_text_uses_one_request_for_every_d,
                limits.pageSentencesPerRequest,
            ),
        )
    }
}

@Composable
private fun OfferSection(state: PremiumState, limits: PlanLimits?, actions: PremiumActions) {
    PremiumSection(PREMIUM) {
        PlanTerms(limits)
        // Only while the backend sells Premium to this account in Google Play (`library.google_purchases`).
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
            Text(stringResource(if (yearly) R.string.a_year else R.string.a_month, plan.price))
            plan.monthlyPrice?.let {
                Text(
                    stringResource(R.string.a_month, it),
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
