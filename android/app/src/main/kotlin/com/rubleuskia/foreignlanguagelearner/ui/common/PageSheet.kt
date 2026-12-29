package com.rubleuskia.foreignlanguagelearner.ui.common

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

/** A page over the current screen with its title and "Done", which carries [doneTag] (a sheet on iOS). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageSheet(title: String, doneTag: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { Text(title) },
                    actions = {
                        TextButton(onClick = onDismiss, modifier = Modifier.testTag(doneTag)) {
                            Text(stringResource(R.string.done))
                        }
                    },
                )
            },
        ) { padding -> Column(Modifier.padding(padding)) { content() } }
    }
}
