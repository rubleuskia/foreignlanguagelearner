package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationRequest
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput

/**
 * `ContextAnalysisServing` on iOS: the backend's contextual translation of a selection. The `network` module's
 * `ContextAnalysisService` implements it; until it is wired, [UnavailableContextAnalysisGateway] answers.
 * Failures are [ContextAnalysisException]s with the `core` error codes.
 */
fun interface ContextAnalysisGateway {
    suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult
}

/**
 * The sentences of a page translated together by the backend, one translation for each in the same order
 * (`docs/PARALLEL_TEXT.md` §6). Failures are [ContextAnalysisException]s, as for [ContextAnalysisGateway].
 */
fun interface PageTranslationGateway {
    suspend fun translate(request: PageTranslationRequest): List<String>
}

/** `WordExplanationServing` on iOS: one word of a context breakdown explained by the backend, cached by input. */
fun interface WordExplanationGateway {
    suspend fun explain(input: WordExplanationInput): WordExplanation
}

/** Contextual translation is not configured: the status the screens show while the account client is absent. */
object UnavailableContextAnalysisGateway : ContextAnalysisGateway {
    override suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult =
        throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
}

object UnavailableWordExplanationGateway : WordExplanationGateway {
    override suspend fun explain(input: WordExplanationInput): WordExplanation =
        throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
}
