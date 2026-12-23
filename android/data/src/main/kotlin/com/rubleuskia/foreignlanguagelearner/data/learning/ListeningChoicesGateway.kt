package com.rubleuskia.foreignlanguagelearner.data.learning

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ListeningChoices
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage

/** What the listening exercise asks the backend for: the phrase and its dictionary translation (`ListeningInput` on iOS). */
data class ListeningRequest(
    val phrase: String,
    val dictionaryTranslation: String,
    val sourceLanguage: String,
    val targetLanguage: String,
) {
    /** The backend generates choices for the six book languages into Russian only (`ListeningPayload.isSupported`). */
    val isSupported: Boolean
        get() = SourceLanguage.canonical(sourceLanguage) in SourceLanguage.supportedCodes && targetLanguage == TARGET_LANGUAGE

    private companion object {
        const val TARGET_LANGUAGE = "ru"
    }
}

/**
 * The generated answer options of a listening card (`AccountTranslationClient.listeningChoices` on iOS). The app
 * binds it to the `network` module's account client behind the account gate; failures are [ContextAnalysisException]s
 * and the round falls back to the offline distractors.
 */
fun interface ListeningChoicesGateway {
    suspend fun choices(request: ListeningRequest): ListeningChoices
}

/** No backend: every request is `missingConfiguration`. Tests use it where the offline distractors are the point. */
object UnavailableListeningChoicesGateway : ListeningChoicesGateway {
    override suspend fun choices(request: ListeningRequest): ListeningChoices =
        throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
}
