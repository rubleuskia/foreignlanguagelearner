package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSelectionDock
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection

/** The reader's selection dock, and the slot under the text where it stands in for the player bar. */
@Composable
internal fun SelectionDock(
    selection: ReaderTextSelection,
    state: ReaderUiState,
    viewModel: ReaderViewModel,
    modifier: Modifier,
    /** On a phone on its side: tighter, and scrollable when it is still taller than the window. */
    compact: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    ReaderSelectionDock(
        selection = selection,
        quickTranslation = state.dock.quickTranslation,
        inDictionary = state.dock.inDictionary,
        canAdd = state.dock.canAdd,
        audio = state.dock.audio,
        onAdd = viewModel.selection::add,
        onExplain = viewModel.selection::explain,
        onListen = { viewModel.selection.listen() },
        onSentence = viewModel.selection::sentence,
        onCopy = { clipboard.setText(AnnotatedString(selection.text)) },
        onClose = viewModel.selection::clear,
        onDownloadLanguages = viewModel.selection::downloadLanguages,
        modifier = modifier,
        onAsk = viewModel::askAboutSentence,
        compact = compact,
    )
}

/**
 * The player bar, or the dock in its place while a selection exists. The slot keeps the player's height so the
 * text is not re-paginated under the selection; a taller dock grows upwards over the page footer, as the iOS
 * overlay does, and [onCoversText] says by how much, so the text can keep the selected line above it.
 */
@Composable
internal fun PlayerSlot(
    state: ReaderUiState,
    viewModel: ReaderViewModel,
    requestPlayback: () -> Unit,
    selection: ReaderTextSelection?,
    onCoversText: (Dp) -> Unit,
) {
    val density = LocalDensity.current
    var playerHeight by remember { mutableIntStateOf(0) }
    if (selection == null || playerHeight == 0) {
        PlayerBar(
            state,
            viewModel,
            requestPlayback,
            compact = false,
            Modifier.onSizeChanged { playerHeight = it.height },
        )
    } else {
        Box(Modifier.fillMaxWidth().height(with(density) { playerHeight.toDp() })) {
            SelectionDock(
                selection,
                state,
                viewModel,
                Modifier
                    .align(Alignment.BottomCenter)
                    .wrapContentHeight(Alignment.Bottom, unbounded = true)
                    .onSizeChanged { dock ->
                        val above = (dock.height - playerHeight).coerceAtLeast(0)
                        onCoversText(with(density) { above.toDp() })
                    }
                    .padding(12.dp),
            )
        }
    }
}
