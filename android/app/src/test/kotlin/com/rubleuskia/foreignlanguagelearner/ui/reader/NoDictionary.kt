package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** A dictionary that has nothing and saves nothing. */
class NoDictionary : ReaderDictionaryActions {
    override val canExplain: Boolean = false

    override suspend fun isInDictionary(preview: SelectionTranslationPreview): Boolean = false

    override suspend fun addFromSelection(preview: SelectionTranslationPreview) = DictionarySave(needsSetup = false)

    override suspend fun undoLastAdd(): Boolean = false

    override fun quickTranslation(preview: SelectionTranslationPreview): Flow<String?> = flowOf(null)

    override suspend fun saveAnswer(preview: SelectionTranslationPreview, question: String, answer: String) = Unit

    override suspend fun explanation(preview: SelectionTranslationPreview): SelectionExplanation =
        object : SelectionExplanation {
            override val state: StateFlow<ExplanationState> =
                MutableStateFlow(ExplanationState(preview.selectedText, preview.sourceTitle))

            override suspend fun start() = Unit

            override suspend fun save() = Unit

            override suspend fun retry() = Unit

            override suspend fun dismiss() = Unit
        }
}
