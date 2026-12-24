package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.context.QuestionQuota
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionAnswer
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionKind
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** `SentenceQuestionService` on iOS: a repeated question spends no question and reports the newest quota. */
class CachingSentenceQuestionGatewayTest {
    private val requests = ArrayList<SentenceQuestionRequest>()
    private var quota = QuestionQuota(limit = 20, used = 1, remaining = 19)
    private val gateway = CachingSentenceQuestionGateway { request ->
        requests.add(request)
        quota = quota.copy(used = quota.used + 1, remaining = quota.remaining - 1)
        SentenceQuestionAnswer("answer ${requests.size}", quota)
    }

    private fun request(sentence: String, kind: SentenceQuestionKind = SentenceQuestionKind.GRAMMAR) =
        SentenceQuestionRequest(sentence, null, kind, null, "pl", "ru")

    @Test fun aRepeatedQuestionIsAnsweredFromTheCacheWithTheNewestQuota() = runTest {
        val first = gateway.ask(request("Kot śpi."))
        assertEquals("answer 1", first.answer)
        val second = gateway.ask(request("Pies biega."))
        assertEquals(2, requests.size)
        val repeated = gateway.ask(request("Kot śpi."))
        assertEquals(2, requests.size)
        assertEquals("answer 1", repeated.answer)
        assertEquals(second.quota, repeated.quota)
    }

    @Test fun aDifferentKindOfQuestionAboutTheSameSentenceIsANewRequest() = runTest {
        gateway.ask(request("Kot śpi.", SentenceQuestionKind.GRAMMAR))
        gateway.ask(request("Kot śpi.", SentenceQuestionKind.SIMPLER))
        assertEquals(2, requests.size)
    }

    @Test fun theOldestAnswerLeavesTheCacheAfterTheCapacity() = runTest {
        for (index in 0..CachingSentenceQuestionGateway.CAPACITY) gateway.ask(request("Zdanie $index."))
        assertEquals(CachingSentenceQuestionGateway.CAPACITY + 1, requests.size)
        gateway.ask(request("Zdanie 1."))
        assertEquals(CachingSentenceQuestionGateway.CAPACITY + 1, requests.size)
        gateway.ask(request("Zdanie 0."))
        assertEquals(CachingSentenceQuestionGateway.CAPACITY + 2, requests.size)
    }
}
