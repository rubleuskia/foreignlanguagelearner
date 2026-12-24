package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
import com.rubleuskia.foreignlanguagelearner.reader.DockAudioState
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import kotlinx.coroutines.delay

/**
 * `SelectionTranslationView` on iOS, as a bottom sheet: the original, the phrase audio with its speed, the
 * contextual translation with the word breakdown (or the saved sentence translation the "Sentence" button opened),
 * the source sentence, the book, and "Add to Dictionary"; every text has its copy button. A failure for want of
 * an account or the setting links to "How to get translations" instead of "Retry". The sheet exists while
 * [ReaderSelectionActions.explanation] holds a request.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionExplanationSheet(selection: ReaderSelectionActions, onOpenTranslationHelp: () -> Unit) {
    val explanation by selection.explanation.collectAsStateWithLifecycle()
    val current = explanation ?: return
    val state by current.state.collectAsStateWithLifecycle()
    val audio by selection.explanationAudio.collectAsStateWithLifecycle(initialValue = null)
    val rate by selection.phraseRate.collectAsStateWithLifecycle(initialValue = PlaybackRate.NORMAL)
    ModalBottomSheet(
        onDismissRequest = selection::closeExplanation,
        modifier = Modifier.testTag("reader.explanation"),
    ) {
        SelectionExplanationContent(
            state = state,
            audio = audio,
            rate = rate,
            callbacks = ExplanationCallbacks(
                onSave = selection::saveFromExplanation,
                onClose = selection::closeExplanation,
                onRetry = selection::retryExplanation,
                onListen = { if (audio?.isPlaying == true) selection.pause() else selection.listenExplanation() },
                onRate = selection::setPhraseRate,
                onOpenTranslationHelp = onOpenTranslationHelp,
            ),
        )
    }
}

/** The sheet's content, without the sheet: [audio] is `null` when the phrase has no audio on this device. */
@Composable
internal fun SelectionExplanationContent(
    state: ExplanationState,
    audio: DockAudioState?,
    rate: PlaybackRate,
    callbacks: ExplanationCallbacks,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            stringResource(if (state.saved) R.string.added_to_dictionary else R.string.translate_in_context),
            style = MaterialTheme.typography.titleMedium,
        )
        Section(stringResource(R.string.original)) {
            CopyableText(
                text = state.original,
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                tag = "preview.original",
                copyLabel = stringResource(R.string.copy_original),
                copyTag = "preview.copy-original",
            )
        }
        Section(stringResource(R.string.phrase_audio)) { AudioRow(audio, rate, callbacks) }
        Section(stringResource(if (state.cached) R.string.translation else R.string.context_explanation)) {
            Analysis(state, callbacks)
        }
        when {
            !state.cached && state.sourceSentence != null -> Section(stringResource(R.string.source_sentence)) {
                CopyableText(
                    text = state.sourceSentence.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif),
                    tag = "preview.source-sentence",
                    copyLabel = stringResource(R.string.copy_source_sentence),
                    copyTag = "preview.copy-source-sentence",
                )
            }
            state.contextUnavailable -> Section(stringResource(R.string.source_context)) {
                Text(
                    stringResource(R.string.context_is_unavailable),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Section(
            stringResource(R.string.source),
        ) { Text(state.sourceTitle, style = MaterialTheme.typography.bodyMedium) }
        localizedMessage(state.errorMessage)?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = callbacks.onSave,
                enabled = !state.saved,
                modifier = Modifier.weight(1f).testTag("preview.add-to-dictionary"),
            ) {
                Text(stringResource(if (state.saved) R.string.added_to_dictionary else R.string.add_to_dictionary))
            }
            OutlinedButton(onClick = callbacks.onClose, modifier = Modifier.testTag("preview.close")) {
                Text(stringResource(R.string.close))
            }
        }
    }
}

/** `audioContent` on iOS: play or pause the phrase (or the sentence) and choose the speed. */
@Composable
private fun AudioRow(audio: DockAudioState?, rate: PlaybackRate, callbacks: ExplanationCallbacks) {
    if (audio == null) {
        Text(
            stringResource(R.string.audio_unavailable_on_this_device),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("preview.audio-unavailable"),
        )
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = callbacks.onListen, modifier = Modifier.testTag("preview.play-audio")) {
            Icon(if (audio.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(if (audio.isPlaying) R.string.pause else R.string.play))
        }
        Spacer(Modifier.weight(1f))
        PlaybackRateMenu(rate, callbacks.onRate, tag = "preview.rate")
    }
}

@Composable
private fun Analysis(state: ExplanationState, callbacks: ExplanationCallbacks) {
    when (state.status) {
        ExplanationState.Status.IDLE, ExplanationState.Status.TRANSLATING -> if (state.translation != null) {
            Result(state)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.padding(2.dp).testTag("preview.progress"))
                Text(stringResource(R.string.translating_phrase), style = MaterialTheme.typography.bodyMedium)
            }
        }
        ExplanationState.Status.READY -> Result(state)
        ExplanationState.Status.FAILED -> Failure(state, callbacks)
    }
}

@Composable
private fun Failure(state: ExplanationState, callbacks: ExplanationCallbacks) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            localizedMessage(state.failureMessage).orEmpty(),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("preview.error"),
        )
        if (state.saved) {
            Text(
                stringResource(R.string.the_phrase_is_saved_its_translation_will_be_added_later),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.needsSetup) {
            Text(
                stringResource(R.string.contextual_translation_is_not_set_up),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = callbacks.onOpenTranslationHelp,
                modifier = Modifier.testTag("preview.translation-settings"),
            ) {
                Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.how_to_get_translations))
            }
        } else {
            TextButton(onClick = callbacks.onRetry, modifier = Modifier.testTag("preview.retry")) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

/** The word explanations, then the phrase translation under its "Overall translation" caption, as on iOS. */
@Composable
private fun Result(state: ExplanationState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.explanation?.takeIf { it.isNotEmpty() }?.let { explanation ->
            CopyableText(
                text = explanation,
                style = MaterialTheme.typography.bodyMedium,
                tag = "preview.explanation",
                copyLabel = stringResource(R.string.copy_word_explanations),
                copyTag = "preview.copy-word-explanations",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.explanation != null) {
            Text(
                stringResource(R.string.overall_translation),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CopyableText(
            text = state.translation.orEmpty(),
            style = MaterialTheme.typography.bodyLarge,
            tag = "preview.translation",
            copyLabel = stringResource(R.string.copy_phrase_translation),
            copyTag = "preview.copy-translation",
        )
    }
}

/** `CopyableContentRow` on iOS: the text with a copy button beside it; the button shows a tick after a copy. */
@Composable
private fun CopyableText(
    text: String,
    style: TextStyle,
    tag: String,
    copyLabel: String,
    copyTag: String,
    color: Color = Color.Unspecified,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MILLIS)
            copied = false
        }
    }
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = style, color = color, modifier = Modifier.weight(1f).testTag(tag))
        IconButton(
            onClick = {
                clipboard.setText(AnnotatedString(text))
                copied = true
            },
            modifier = Modifier.testTag(copyTag),
        ) {
            Icon(
                if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                contentDescription = if (copied) stringResource(R.string.copied) else copyLabel,
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}

private const val COPIED_MILLIS = 1_500L
