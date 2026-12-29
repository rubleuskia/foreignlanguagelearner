package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.cloud.CloudStorageState
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.PageSheet
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.presentsError

/**
 * The page "Books in the cloud" over the current screen: the person's own books in the cloud, the largest first, each
 * with "Delete from cloud". It is how a full storage is freed, with or without Premium.
 */
@Composable
fun CloudStorageSheet(onDismiss: () -> Unit, viewModel: CloudStorageViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.load() }
    PageSheet(stringResource(R.string.books_in_the_cloud), "storage.done", onDismiss) {
        CloudStorageContent(state, onDelete = viewModel::delete)
    }
}

@Composable
fun CloudStorageContent(state: CloudStorageState, onDelete: (String) -> Unit) {
    val context = LocalContext.current
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("storage.sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.usage?.let {
            Text(
                stringResource(
                    R.string.your_books_in_the_cloud_of,
                    Formatting.storage(context, it.used),
                    Formatting.storage(context, it.limit),
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("storage.usage"),
            )
        }
        if (state.loading && !state.loaded) InlineProgress(stringResource(R.string.loading))
        localizedMessage(state.error)?.let {
            Text(it, Modifier.presentsError(it).testTag("storage.error"), color = MaterialTheme.colorScheme.error)
        }
        for (book in state.books) {
            HorizontalDivider()
            StoredBook(book, busy = state.deleting != null) { confirming = book.id }
        }
    }
    confirming?.let { id ->
        DeleteDialog(
            onConfirm = {
                confirming = null
                onDelete(id)
            },
            onDismiss = { confirming = null },
        )
    }
}

@Composable
private fun StoredBook(book: CloudAlignmentJob, busy: Boolean, onDelete: () -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().testTag("storage.book.${book.id}"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(book.title)
            book.storedBytes?.let {
                Text(
                    Formatting.storage(context, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        TextButton(onClick = onDelete, enabled = !busy, modifier = Modifier.testTag("storage.delete.${book.id}")) {
            Text(stringResource(R.string.delete_from_cloud), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun DeleteDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_this_book_from_the_cloud)) },
        text = { Text(stringResource(R.string.the_book_stays_on_this_device_it_can_no_longer_be)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("storage.confirm")) {
                Text(stringResource(R.string.delete_from_cloud))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
