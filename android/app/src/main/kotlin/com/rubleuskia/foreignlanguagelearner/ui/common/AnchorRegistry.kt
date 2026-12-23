package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.debugInspectorInfo

/**
 * Where the controls that tips and the tour point at are on screen, by their identifier (the same `area.element`
 * names as their test tags and the iOS accessibility identifiers). A control registers while it is laid out and
 * leaves when it goes, so an absent control (no "Listen" without phrase audio) is simply not in [keys]; that is
 * how the tour skips the steps whose control is missing, as `GuidedTour.register` does on iOS.
 */
@Stable
class AnchorRegistry {
    private val entries = mutableStateMapOf<String, Rect>()

    /** The identifiers of the controls on screen right now. */
    val keys: Set<String> get() = entries.keys

    /** The bounds of a control in window coordinates, or null when it is not on screen. */
    operator fun get(key: String): Rect? = entries[key]

    fun update(key: String, bounds: Rect) {
        if (entries[key] != bounds) entries[key] = bounds
    }

    fun remove(key: String) {
        entries.remove(key)
    }
}

/** The registry of the enclosing tour or tip host; null where nothing points at controls. */
val LocalAnchorRegistry = staticCompositionLocalOf<AnchorRegistry?> { null }

@Composable
fun rememberAnchorRegistry(): AnchorRegistry = remember { AnchorRegistry() }

/**
 * Registers this composable in the enclosing [AnchorRegistry] under [key] while it is on screen. Without a
 * registry the modifier does nothing, so screens may carry anchors unconditionally.
 */
fun Modifier.anchor(key: String): Modifier = composed(
    inspectorInfo = debugInspectorInfo {
        name = "anchor"
        value = key
    },
) {
    val registry = LocalAnchorRegistry.current ?: return@composed this
    DisposableEffect(registry, key) {
        onDispose { registry.remove(key) }
    }
    onGloballyPositioned { coordinates ->
        if (coordinates.isAttached) registry.update(key, coordinates.boundsInWindow())
    }
}
