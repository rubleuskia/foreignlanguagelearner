package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionAnswer
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest

/**
 * "Ask about the sentence" (`docs/PARALLEL_TEXT.md` §3): one question about a sentence of the book, answered by the
 * account backend (`POST /v1/sentence-questions`). The app binds it to the `network` module's account client behind
 * the account gate; failures are [ContextAnalysisException]s, a spent daily quota
 * [ContextAnalysisError.QUESTION_LIMIT_REACHED].
 */
fun interface SentenceQuestionGateway {
    suspend fun ask(request: SentenceQuestionRequest): SentenceQuestionAnswer
}

/** No backend: every question is `missingConfiguration`. */
object UnavailableSentenceQuestionGateway : SentenceQuestionGateway {
    override suspend fun ask(request: SentenceQuestionRequest): SentenceQuestionAnswer =
        throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
}
