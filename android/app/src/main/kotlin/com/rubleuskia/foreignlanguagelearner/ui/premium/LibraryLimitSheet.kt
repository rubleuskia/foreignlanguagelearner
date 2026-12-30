package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.PremiumTerms
import com.rubleuskia.foreignlanguagelearner.ui.common.PageSheet

/** Shows the limits screen over the current one when a limit stopped the learner (`libraryLimitSheet` on iOS). */
@Composable
fun LibraryLimitSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) =
    PageSheet(PREMIUM, "premium.done", onDismiss, content)

/** The sheet for [limit], or nothing while there is none. */
@Composable
fun LibraryLimitSheet(limit: LibraryLimit?, onDismiss: () -> Unit) {
    if (limit != null) LibraryLimitSheet(onDismiss) { PremiumScreen(limit) }
}

/**
 * The sheet for [limit] in front of an action that needs Premium; [onPremium] goes on with it when the page closes with
 * Premium active (`premiumOfferSheet` on iOS).
 */
@Composable
fun PremiumOfferSheet(limit: LibraryLimit?, onDismiss: () -> Unit, onPremium: () -> Unit) {
    if (limit == null) return
    val premium: PremiumViewModel = hiltViewModel()
    LibraryLimitSheet(limit) {
        onDismiss()
        if (premium.state.value.premium) onPremium()
    }
}

/**
 * Beside a failure that only Premium fixes (`ContextAnalysisError.needsPremium`), instead of "Retry"; nothing while
 * Premium is not on sale to this account ([LocalPremiumTerms]). The first such failure after the app starts opens the
 * page by itself, unless the failure is of work the learner did not ask for ([opensByItself]); later ones leave it to
 * the button. [onRetry] runs when the page closes with Premium active.
 */
@Composable
fun PremiumOfferButton(tag: String, opensByItself: Boolean = true, onRetry: () -> Unit) {
    if (!LocalPremiumTerms.current.onSale) return
    var open by rememberSaveable { mutableStateOf(false) }
    if (opensByItself) LaunchedEffect(Unit) { if (PremiumOffer.takeFirst()) open = true }
    TextButton(onClick = { open = true }, modifier = Modifier.testTag(tag)) {
        Icon(Icons.Filled.Verified, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.get_premium))
    }
    PremiumOfferSheet(LibraryLimit.MODEL_REQUESTS.takeIf { open }, onDismiss = { open = false }, onPremium = onRetry)
}

/**
 * What the account backend last said about the plans, known to every screen of the open profile without asking: whether
 * Premium is sold to this account on this device, and the numbers of the plans. The default is what a guest and an
 * account that was never online have: nothing on sale, no numbers.
 */
val LocalPremiumTerms = staticCompositionLocalOf { PremiumTerms() }

/** Whether the Premium page has already opened by itself in this process. */
internal object PremiumOffer {
    var shown = false

    fun takeFirst(): Boolean = !shown.also { shown = true }
}

/** The name of the subscription, the same in every language. */
internal const val PREMIUM = "Premium"
