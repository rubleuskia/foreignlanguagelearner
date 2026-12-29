package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit

/** Shows the limits screen over the current one when a limit stopped the learner (`libraryLimitSheet` on iOS). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryLimitSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { Text(PREMIUM) },
                    actions = {
                        TextButton(onClick = onDismiss, modifier = Modifier.testTag("premium.done")) {
                            Text(stringResource(R.string.done))
                        }
                    },
                )
            },
        ) { padding -> Column(Modifier.padding(padding)) { content() } }
    }
}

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
 * Beside a failure that only Premium fixes (`ContextAnalysisError.needsPremium`), instead of "Retry". The first such
 * failure after the app starts opens the page by itself; later ones leave it to the button. [onRetry] runs when the page
 * closes with Premium active.
 */
@Composable
fun PremiumOfferButton(tag: String, onRetry: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (PremiumOffer.takeFirst()) open = true }
    TextButton(onClick = { open = true }, modifier = Modifier.testTag(tag)) {
        Icon(Icons.Filled.Verified, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.get_premium))
    }
    PremiumOfferSheet(LibraryLimit.MODEL_REQUESTS.takeIf { open }, onDismiss = { open = false }, onPremium = onRetry)
}

/** Whether the Premium page has already opened by itself in this process. */
internal object PremiumOffer {
    var shown = false

    fun takeFirst(): Boolean = !shown.also { shown = true }
}

/** The name of the subscription, the same in every language. */
internal const val PREMIUM = "Premium"
