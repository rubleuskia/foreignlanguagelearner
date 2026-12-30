package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.json
import com.rubleuskia.foreignlanguagelearner.network.account.MemoryAccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WordExplanationServiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val result = WordExplanation(
        "Действия, убеждающие поддержать идею.",
        "Здесь речь о выборах.",
        listOf(
            WordExplanation.Example(
                "Studenci rozpoczęli agitację na rzecz budowy nowej biblioteki na kampusie.",
                "Студенты начали агитацию за строительство новой библиотеки в кампусе.",
            ),
            WordExplanation.Example(
                "Mieszkańcy prowadzili agitację, aby zachęcić sąsiadów do udziału w sprzątaniu parku.",
                "Жители вели агитацию, чтобы привлечь соседей к уборке парка.",
            ),
        ),
    )

    @After fun shutdown() = server.shutdown()

    @Test fun cachePersistsAndSeparatesContextOccurrence() = runTest {
        val directory = folder.newFolder()
        val key = WordExplanationCache.key(input())
        val cache = WordExplanationCache(directory)
        assertNull(cache.value(key))
        cache.store(result, key)
        assertTrue(File(directory, "WordExplanations-v1.json").isFile)
        assertEquals(result, WordExplanationCache(directory).value(key))
        val different = WordExplanationInput("agitację", "agitacja", "Inny tekst: agitację", 12, 8, "pl", "ru")
        assertNotEquals(key, WordExplanationCache.key(different))
    }

    @Test fun invalidExamplesAreRejected() = runTest {
        val error = runCatching {
            WordExplanationCache(folder.newFolder()).store(WordExplanation("Valid", "Valid", emptyList()), "k")
        }.exceptionOrNull()
        assertEquals(ContextAnalysisError.INVALID_OUTPUT, (error as ContextAnalysisException).error)
    }

    @Test fun serviceAsksTheBackendOnceAndServesRepeatsFromTheCache() = runTest {
        val credentials = AccountCredentials(
            "client",
            server.url(
                "/",
            ).toString(),
            SignInProvider.GOOGLE, "s", null, null, true, "access", "refresh", System.currentTimeMillis() + 900_000,
        )
        val session = AccountTestSupport.session(
            server,
            MemoryAccountCredentialStore(credentials),
            HttpExchange.client(45),
        )
        val client = AccountTranslationClient(session, server.url("/"), HttpExchange.client(45))
        val cache = WordExplanationCache(folder.newFolder())
        var enabled = true
        val service = WordExplanationService(cache, client, { enabled })
        server.enqueue(
            json(
                """{"schema_version":1,"request_id":"r","state":"succeeded",""" +
                    """"result":{"definition":"Действия.","meaningInContext":"Выборы.",""" +
                    """"examples":[{"phrase":"Prowadzili agitację.","translation":"Вели агитацию."}]}}""",
            ),
        )
        val first = service.explain(input())
        assertEquals("Выборы.", first.meaningInContext)
        assertEquals(first, service.explain(input()))
        assertEquals(1, server.requestCount)
        enabled = false
        assertEquals(first, service.explain(input()))
        val error = runCatching { service.explain(input().copy(lemma = "inny")) }.exceptionOrNull()
        assertEquals(ContextAnalysisError.MISSING_CONFIGURATION, (error as ContextAnalysisException).error)
    }

    private fun input() = WordExplanationInput(
        "agitację",
        "agitacja",
        "Prowadził agitację wyborczą.",
        10,
        8,
        "pl",
        "ru",
    )
}
