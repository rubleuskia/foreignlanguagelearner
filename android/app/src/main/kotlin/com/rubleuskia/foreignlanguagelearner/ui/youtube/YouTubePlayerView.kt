package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView

/** The place of the [player] on the screen. A `WebView` paints its background over everything it is not clipped from. */
@Composable
fun YouTubePlayerView(player: YouTubePlayer, modifier: Modifier = Modifier) {
    AndroidView(
        factory = player::attach,
        onRelease = { player.detach() },
        modifier = modifier.clipToBounds().testTag("youtube.player"),
    )
}
