package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class ContextAnalysisServiceTest {
    @get:Rule val folder = TemporaryFolder()

    private class GatedProvider : ContextAnalysisProvider {
        val gate = CompletableDeferred<Unit>()
        var started = 0
        override suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult {
            started += 1
            gate.await()
            return ContextualPhraseResult("ok ${request.revision}", "")
        }
    }

    @Test fun oneRunsOneWaitsAndTheThirdIsBusy() = runBlocking {
        val provider = GatedProvider()
        val service = ContextAnalysisService(provider, { true }, DiagnosticLog(folder.newFile("log.json")))
        val scope = CoroutineScope(Dispatchers.Default)
        val first = scope.async { service.analyze(request(1)) }
        while (provider.started == 0) yield()
        val second = scope.async { service.analyze(request(2)) }
        // A single yield let the third request overtake the second on a slow runner and wait instead of failing.
        while (!service.isSaturated) yield()
        val third = runCatching { withTimeout(5_000) { service.analyze(request(3)) } }.exceptionOrNull()
        assertEquals(ContextAnalysisError.BUSY, (third as ContextAnalysisException).error)
        provider.gate.complete(Unit)
        assertEquals("ok 1", withTimeout(5_000) { first.await() }.directTranslation)
        assertEquals("ok 2", withTimeout(5_000) { second.await() }.directTranslation)
        assertEquals(2, provider.started)
    }

    @Test fun disabledCloudAnalysisAndFailuresAreLoggedWithoutLeakingText() = runBlocking {
        val log = DiagnosticLog(folder.newFile("log.json"))
        val service = ContextAnalysisService({ error("unused") }, { false }, log)
        val request = request(1)
        val error = runCatching { service.analyze(request) }.exceptionOrNull()
        assertEquals(ContextAnalysisError.MISSING_CONFIGURATION, (error as ContextAnalysisException).error)
        val entries = Json.parseToJsonElement(log.export().toString(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
        assertEquals(1, entries.size)
        assertEquals("context_analysis_failed", entries[0]["event"]!!.jsonPrimitive.content)
        assertEquals("missingConfiguration", entries[0]["error"]!!.jsonPrimitive.content)
        assertEquals(request.requestID.toString().uppercase(), entries[0]["requestID"]!!.jsonPrimitive.content)
        assertTrue(!log.export().toString(Charsets.UTF_8).contains("agitację"))
    }

    private fun request(revision: Int): ContextAnalysisRequest = ContextAnalysisRequestBuilder.build(
        ContextAnalysisRequestBuilder.Input(
            requestID = UUID.randomUUID(),
            subject = ContextAnalysisSubject.Preview(UUID.randomUUID()),
            revision = revision,
            expectedSelectedText = "agitację wyborczą",
            context = SelectionContext("Prowadził agitację wyborczą.", Utf16Range(10, 17)),
            sourceLanguage = "pl",
            targetLanguage = "ru",
        ),
    )
}
