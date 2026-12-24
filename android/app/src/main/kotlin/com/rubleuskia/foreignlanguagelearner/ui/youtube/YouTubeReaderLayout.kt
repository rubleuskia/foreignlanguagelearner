package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.ui.common.isCompactHeight

/**
 * The video with its hints and buttons above the text. On a phone on its side they would leave the text and the
 * selection dock no height at all, so there the video stands beside the text. One layout places both, not a row and a
 * column: the saved state of the slots (whether the text follows the video) belongs to their place in the composition
 * and would be lost with it on a rotation.
 */
@Composable
internal fun YouTubeReaderLayout(
    video: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    text: @Composable () -> Unit,
) {
    val beside = isCompactHeight()
    Layout(
        content = {
            Box(propagateMinConstraints = true) { video() }
            Column { controls() }
            Box(propagateMinConstraints = true) { text() }
        },
        modifier = Modifier.fillMaxSize(),
    ) { (videoSlot, controlsSlot, textSlot), constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val videoWidth = if (beside) width / 2 else width
        val bar = controlsSlot.measure(Constraints(minWidth = videoWidth, maxWidth = videoWidth, maxHeight = height))
        val room = height - bar.height
        val player = videoSlot.measure(
            Constraints.fixed(videoWidth, if (beside) room else minOf(room, VIDEO_HEIGHT.roundToPx())),
        )
        val transcript = textSlot.measure(
            if (beside) Constraints.fixed(width - videoWidth, height) else Constraints.fixed(width, room - player.height),
        )
        layout(width, height) {
            player.placeRelative(0, 0)
            bar.placeRelative(0, player.height)
            if (beside) transcript.placeRelative(videoWidth, 0) else transcript.placeRelative(0, height - transcript.height)
        }
    }
}

private val VIDEO_HEIGHT = 220.dp
