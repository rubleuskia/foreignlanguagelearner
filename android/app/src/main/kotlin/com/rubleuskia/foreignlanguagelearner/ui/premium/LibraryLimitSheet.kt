package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit

/** Shows the limits screen over the current one when adding a book was refused (`libraryLimitSheet` on iOS). */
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

/** The name of the subscription, the same in every language. */
internal const val PREMIUM = "Premium"
