package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.data.translation.UnavailableWordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.reader.QuickTranslation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** A dictionary that has nothing and saves nothing; every save fails with [failure] when there is one. */
class NoDictionary(private val failure: Throwable? = null) : ReaderDictionaryActions {
    override val wordExplanations: WordExplanationGateway = UnavailableWordExplanationGateway

    override suspend fun isInDictionary(preview: SelectionTranslationPreview): Boolean = false

    override suspend fun addFromSelection(preview: SelectionTranslationPreview): DictionarySave {
        failure?.let { throw it }
        return DictionarySave(needsSetup = false)
    }

    override suspend fun undoLastAdd(): Boolean = false

    override fun quickTranslation(preview: SelectionTranslationPreview): Flow<QuickTranslation> =
        flowOf(QuickTranslation())

    override fun downloadLanguages(preview: SelectionTranslationPreview) = Unit

    override suspend fun saveAnswer(preview: SelectionTranslationPreview, question: String, answer: String) {
        failure?.let { throw it }
    }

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
