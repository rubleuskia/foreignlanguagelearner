package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.translation.ModelDownloadState
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpButton
import kotlinx.coroutines.delay

@Composable
internal fun TranslationSection(
    entry: DictionaryEntryEntity,
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
    onOpenTranslationHelp: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.translation))
        val draft = state.translationDraft
        if (draft != null) {
            val translation = rememberFieldText(draft, viewModel::setTranslationDraft)
            OutlinedTextField(
                value = translation.text,
                onValueChange = translation::edit,
                modifier = Modifier.fillMaxWidth().testTag("dictionary.translation-editor"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = viewModel::saveTranslation,
                    modifier = Modifier.testTag("dictionary.save-translation"),
                ) {
                    Text(stringResource(R.string.save))
                }
                TextButton(onClick = viewModel::cancelTranslationEdit) { Text(stringResource(R.string.cancel)) }
            }
            return
        }
        if (state.hasTranslation) {
            Text(
                entry.translationText.orEmpty(),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("dictionary.detail-translation"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = viewModel::editTranslation,
                    modifier = Modifier.testTag("dictionary.edit-translation"),
                ) {
                    Text(stringResource(R.string.edit_translation))
                }
                CopyTranslationButton(entry.translationText.orEmpty())
            }
            state.replacement?.let { ReplacementStatus(it, state, viewModel) }
        } else {
            TranslationStatusBlock(entry, state, viewModel)
            TranslationHelpButton("dictionary.translation-help", onOpenTranslationHelp)
        }
    }
}

/** `CopyButton` of the phrase page: copies the translation and shows a tick for a moment, "Copied" to a screen reader. */
@Composable
private fun CopyTranslationButton(value: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val copiedText = stringResource(R.string.copied)
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MILLIS)
            copied = false
        }
    }
    IconButton(
        onClick = {
            clipboard.setText(AnnotatedString(value))
            copied = true
        },
        modifier = Modifier
            .testTag("dictionary.copy-translation")
            .semantics { stateDescription = if (copied) copiedText else "" },
    ) {
        Icon(
            if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
            contentDescription = stringResource(R.string.copy_translation),
        )
    }
}

private const val COPIED_MILLIS = 1_500L

/** Why "Translate again" has not replaced the translation above, or that it is under way. */
@Composable
private fun ReplacementStatus(
    status: TranslationStatus,
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
) {
    val needsDownload = status == TranslationStatus.NEEDS_DOWNLOAD
    Text(
        statusExplanation(status, needsDownload),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("dictionary.replacement-status"),
    )
    if (needsDownload) DownloadBlock(state, viewModel)
}

/** The waiting, download, failed and unsupported states with their actions. */
@Composable
private fun TranslationStatusBlock(
    entry: DictionaryEntryEntity,
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
) {
    Text(
        translationStatusText(entry),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("dictionary.detail-translation"),
    )
    Text(
        statusExplanation(entry.translationStatus, state.needsDownload),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (state.needsDownload) DownloadBlock(state, viewModel)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (offersTranslateNow(entry, state)) {
            OutlinedButton(onClick = viewModel::translateNow, modifier = Modifier.testTag("dictionary.translate-now")) {
                Text(
                    stringResource(
                        if (entry.translationStatus == TranslationStatus.FAILED) R.string.retry_translation else R.string.translate_now,
                    ),
                )
            }
        }
        OutlinedButton(
            onClick = viewModel::editTranslation,
            modifier = Modifier.testTag("dictionary.enter-translation"),
        ) {
            Text(stringResource(R.string.enter_my_own))
        }
    }
}

/** Retrying an unsupported pair cannot help: "How to get translations" and "Enter my own" are left. */
internal fun offersTranslateNow(entry: DictionaryEntryEntity, state: DictionaryEntryUiState): Boolean =
    !state.needsDownload &&
        entry.translationStatus != TranslationStatus.TRANSLATING &&
        entry.translationStatus != TranslationStatus.UNSUPPORTED

@Composable
private fun statusExplanation(status: TranslationStatus, needsDownload: Boolean): String = when {
    needsDownload -> stringResource(R.string.android_download_the_language_to_translate)
    status == TranslationStatus.TRANSLATING -> stringResource(
        R.string.translating_now_this_may_take_a_moment,
    )
    status == TranslationStatus.FAILED -> stringResource(
        R.string.the_automatic_translation_did_not_work_try_again_or_enter,
    )
    status == TranslationStatus.UNSUPPORTED -> stringResource(
        R.string.android_no_pack_for_this_language_pair,
    )
    else -> stringResource(R.string.the_phrase_is_saved_it_joins_practice_once_it_has_a)
}

/** The explicit language pack download: Wi-Fi only by default, progress and failure inline. */
@Composable
private fun DownloadBlock(state: DictionaryEntryUiState, viewModel: DictionaryEntryViewModel) {
    var wifiOnly by remember { mutableStateOf(true) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("dictionary.download")) {
        when (val download = state.download) {
            ModelDownloadState.Downloading -> InlineProgress(stringResource(R.string.android_downloading_language))
            ModelDownloadState.Downloaded -> Text(
                stringResource(R.string.android_language_downloaded),
                style = MaterialTheme.typography.bodySmall,
            )
            is ModelDownloadState.Failed -> Text(
                Localize.text(androidx.compose.ui.platform.LocalContext.current, download.reason.code),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            ModelDownloadState.Idle -> Unit
        }
        if (state.download != ModelDownloadState.Downloading) {
            Row(
                Modifier
                    .toggleable(value = wifiOnly, role = Role.Checkbox, onValueChange = { wifiOnly = it })
                    .heightIn(min = 48.dp)
                    .testTag("dictionary.download.wifi"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = wifiOnly, onCheckedChange = null)
                Text(stringResource(R.string.android_wifi_only), style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = { viewModel.downloadLanguage(allowCellular = !wifiOnly) },
                modifier = Modifier.testTag("dictionary.download.start"),
            ) { Text(stringResource(R.string.android_download_the_language)) }
        }
    }
}
