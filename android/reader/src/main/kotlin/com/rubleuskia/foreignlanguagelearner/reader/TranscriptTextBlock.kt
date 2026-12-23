package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/**
 * One laid-out block of the chapter: the text, the decorations behind it and the selection
 * rectangles, with its geometry registered for hit-testing. `base` is the chapter offset of
 * `text[0]`; `decorations` and `selection` are read in the draw phase, so a playback tick repaints
 * without recomposing the text.
 */
@Composable
internal fun TranscriptTextBlock(
    text: String,
    base: Int,
    style: TextStyle,
    colors: ReaderColors,
    registry: TranscriptGeometryRegistry,
    pageIndex: Int,
    decorations: () -> TranscriptDecorations,
    selection: () -> Utf16Range?,
    modifier: Modifier = Modifier,
    /** The block's position on the page: parallel-text pages hold one block per sentence. */
    blockIndex: Int = 0,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    DisposableEffect(registry, pageIndex, blockIndex) {
        onDispose { registry.remove(pageIndex, blockIndex) }
    }
    BasicText(
        text = text,
        style = style,
        onTextLayout = { result ->
            layout = result
            registry.layout(pageIndex, result, blockIndex, base)
        },
        modifier = modifier
            .testTag("reader.transcript")
            .onGloballyPositioned { registry.positioned(pageIndex, it, blockIndex) }
            .drawBehind {
                val current = layout ?: return@drawBehind
                drawTranscriptDecorations(current, base, decorations(), colors)
                drawTranscriptSelection(current, base, selection(), colors.selection)
            },
    )
}
