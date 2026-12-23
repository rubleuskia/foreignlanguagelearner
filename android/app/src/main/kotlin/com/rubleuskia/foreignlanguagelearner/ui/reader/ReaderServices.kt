package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.util.UUID
import javax.inject.Inject

/**
 * What the reader needs from the dictionary (`SelectionTranslationCoordinator`, `DictionaryEntry` lookups and
 * the quick translation of `ReaderSelectionDock` on iOS). The reader screen depends on this interface only;
 * `ReaderModule` binds the no-op below until the dictionary layer replaces the binding with its coordinator.
 */
interface ReaderDictionaryActions {
    /** Whether "Explain" has a sheet to open; the dock disables the button otherwise. */
    val canExplain: Boolean get() = false

    /** True when the selected text is already a dictionary entry of this book ("In Dictionary"). */
    suspend fun isInDictionary(text: String, itemID: UUID): Boolean

    /**
     * Save the selection as a dictionary entry: [trackID] and [audioRange] come from the timed transcript
     * when the selection has audio. Throws with the message the "Added" toast should show on failure.
     */
    suspend fun addFromSelection(
        selection: ReaderTextSelection,
        itemID: UUID,
        trackID: String?,
        audioRange: ClosedFloatingPointRange<Double>?,
    )

    /** Reverts the last [addFromSelection]; returns false when there is nothing to undo. */
    suspend fun undoLastAdd(): Boolean

    /** The translation shown under the selected text: the saved one, then an on-device one; `null` while unknown. */
    fun quickTranslation(text: String): Flow<String?>
}

/** The reading-time recorder (`.readingActivity` on iOS): reading while the screen is open, listening while sound plays. */
interface ReaderActivityTracking {
    fun startReading(itemID: UUID)

    fun startListening(itemID: UUID)

    fun stop()
}

/** Until the dictionary arrives: nothing is in the dictionary and saving reports that the dictionary is not available. */
class NoOpReaderDictionaryActions @Inject constructor() : ReaderDictionaryActions {
    override suspend fun isInDictionary(text: String, itemID: UUID): Boolean = false

    override suspend fun addFromSelection(
        selection: ReaderTextSelection,
        itemID: UUID,
        trackID: String?,
        audioRange: ClosedFloatingPointRange<Double>?,
    ) {
        error("The dictionary is not available yet.")
    }

    override suspend fun undoLastAdd(): Boolean = false

    override fun quickTranslation(text: String): Flow<String?> = flowOf(null)
}

class NoOpReaderActivityTracking @Inject constructor() : ReaderActivityTracking {
    override fun startReading(itemID: UUID) = Unit

    override fun startListening(itemID: UUID) = Unit

    override fun stop() = Unit
}
