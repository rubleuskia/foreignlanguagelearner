package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/**
 * Lets the host attach a modifier to the reader's controls by their identifier (the same `reader.*` names as
 * their test tags): the app's first-run tour registers the "Aa" button and the dock buttons as its anchors this
 * way without the reader module knowing about the tour. The default attaches nothing.
 */
fun interface ReaderAnchorProvider {
    fun anchor(id: String): Modifier

    companion object {
        val None = ReaderAnchorProvider { Modifier }
    }
}

val LocalReaderAnchors = staticCompositionLocalOf { ReaderAnchorProvider.None }

/** The host's anchor for [id], if it provides one. */
@Composable
fun Modifier.readerAnchor(id: String): Modifier = then(LocalReaderAnchors.current.anchor(id))
