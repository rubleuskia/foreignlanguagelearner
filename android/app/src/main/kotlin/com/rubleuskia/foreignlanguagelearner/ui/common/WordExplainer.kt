package com.rubleuskia.foreignlanguagelearner.ui.common

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The explanation of one word of a breakdown. */
sealed interface WordExplanationState {
    data object Loading : WordExplanationState

    data class Ready(val explanation: WordExplanation) : WordExplanationState

    /** [code] tells what fixes it: signing in, Premium or another attempt. */
    data class Failed(val message: LocalizableMessage, val code: ContextAnalysisError?) : WordExplanationState
}

/** Which word is open, one at a time as on iOS, and what is known about every word opened so far. */
data class WordExplanations(
    val opened: WordExplanationInput? = null,
    val results: Map<WordExplanationInput, WordExplanationState> = emptyMap(),
) {
    fun isOpen(row: ContextWordRow): Boolean = opened == row.input

    operator fun get(row: ContextWordRow): WordExplanationState = results[row.input] ?: WordExplanationState.Loading
}

/** What the words of a breakdown can ask for. */
class WordBreakdownActions(
    val toggle: (ContextWordRow) -> Unit,
    val retry: (ContextWordRow) -> Unit,
    val openTranslationHelp: () -> Unit,
)

/**
 * The words of a breakdown on a screen: the explanation sheet, the practice card and the phrase page. A word asks the
 * [gateway] when it is opened and keeps the answer; closing it leaves the request running, so opening it again never
 * sends a second one. A failure is asked again by [retry] and by the next opening.
 */
class WordExplainer(private val scope: CoroutineScope, private val gateway: () -> WordExplanationGateway) {
    private val mutable = MutableStateFlow(WordExplanations())
    val state: StateFlow<WordExplanations> = mutable.asStateFlow()

    fun toggle(row: ContextWordRow) {
        if (mutable.value.isOpen(row)) {
            close()
        } else {
            mutable.update { it.copy(opened = row.input) }
            load(row.input)
        }
    }

    fun retry(row: ContextWordRow) = load(row.input)

    fun close() = mutable.update { it.copy(opened = null) }

    private fun load(input: WordExplanationInput) {
        val known = mutable.value.results[input]
        if (known != null && known !is WordExplanationState.Failed) return
        report(input, WordExplanationState.Loading)
        scope.launch {
            val result = try {
                WordExplanationState.Ready(gateway().explain(input))
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                WordExplanationState.Failed(error.localizableMessage, (error as? ContextAnalysisException)?.error)
            }
            report(input, result)
        }
    }

    private fun report(input: WordExplanationInput, result: WordExplanationState) =
        mutable.update { it.copy(results = it.results + (input to result)) }
}
