package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import java.util.UUID

/** The "Listen" slot of the dock: shown when the host resolved phrase audio for the selection. */
data class DockAudioState(val isPlaying: Boolean)

/**
 * Selection state shared by the transcript (which selects) and the dock (which acts). Selecting never
 * opens anything; only a dock button acts, through the callbacks of `ReaderSelectionDock`.
 */
@Stable
class ReaderSelectionModel {
    /** A transient message above the player: "Added · Undo" after a save, or an error. */
    data class Toast(
        /** Why nothing was saved; the host shows it in the interface language. */
        val failure: LocalizableMessage? = null,
        /** The save can be undone; the host's `onUndo` reverts it. */
        val canUndo: Boolean = false,
        /** The failure is one that setting up contextual translation fixes; the toast offers "Learn how". */
        val needsSetup: Boolean = false,
        val id: UUID = UUID.randomUUID(),
    )

    /** What the host should open in a sheet: the selection, with the saved sentence translation when the row asked for it. */
    data class SheetRequest(val selection: ReaderTextSelection, val cachedTranslation: String? = null)

    var selection: ReaderTextSelection? by mutableStateOf(null)
        private set

    /** Incremented to tell the text views to drop their selection. */
    var clearGeneration: Int by mutableIntStateOf(0)
        private set

    var sheetRequest: SheetRequest? by mutableStateOf(null)
    var toast: Toast? by mutableStateOf(null)

    fun update(selection: ReaderTextSelection?) {
        // A new selection supersedes the previous "Added · Undo" toast.
        if (selection != null) toast = null
        this.selection = selection
    }

    fun clear() {
        selection = null
        clearGeneration += 1
    }

    fun reset() {
        clear()
        sheetRequest = null
        toast = null
    }
}
