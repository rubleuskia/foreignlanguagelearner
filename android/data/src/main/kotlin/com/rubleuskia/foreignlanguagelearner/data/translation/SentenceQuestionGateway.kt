package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.QuestionQuota
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionAnswer
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

/**
 * `SentenceQuestionService` on iOS: an answer is kept for its request for the app run, up to [CAPACITY] of them,
 * so a repeated question comes back from here and spends no question. A kept answer carries the newest quota the
 * server reported, not the count it was given with.
 */
class CachingSentenceQuestionGateway(private val delegate: SentenceQuestionGateway) : SentenceQuestionGateway {
    private val lock = Mutex()
    private val answers = LinkedHashMap<SentenceQuestionRequest, String>()
    private var quota: QuestionQuota? = null

    override suspend fun ask(request: SentenceQuestionRequest): SentenceQuestionAnswer {
        lock.withLock { answers[request]?.let { return SentenceQuestionAnswer(it, quota) } }
        val answer = delegate.ask(request)
        lock.withLock {
            answers[request] = answer.answer
            answer.quota?.let { quota = it }
            while (answers.size > CAPACITY) answers.remove(answers.keys.first())
        }
        return answer
    }

    companion object {
        const val CAPACITY = 100
    }
}
