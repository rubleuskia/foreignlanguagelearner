package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import com.rubleuskia.foreignlanguagelearner.network.translation.ContextAnalysisService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

/** The account gateways map the setup states the coordinators read (`needsSetup`) and pass everything else through. */
class AccountGatewaysTest {
    @get:Rule val folder = TemporaryFolder()

    private var cloudEnabled = true
    private var signedIn = true
    private var delegateCalls = 0

    private val request: ContextAnalysisRequest = ContextAnalysisRequestBuilder.build(
        ContextAnalysisRequestBuilder.Input(
            subject = ContextAnalysisSubject.Preview(UUID.randomUUID()),
            revision = 1,
            expectedSelectedText = "agitację",
            context = SelectionContext("Prowadził agitację wśród robotników.", Utf16Range(10, 8)),
            sourceLanguage = "pl",
            targetLanguage = "ru",
        ),
    )

    private val input = WordExplanationInput("agitację", "agitacja", "Prowadził agitację.", 10, 8, "pl", "ru")

    /** The real `ContextAnalysisService` over a scripted provider, so the cloud-off case is the service's own. */
    private fun contextGateway(): AccountContextAnalysisGateway {
        val service = ContextAnalysisService(
            {
                delegateCalls += 1
                ContextualPhraseResult("агитацию", "agitację — agitacja — агитация")
            },
            { cloudEnabled },
            DiagnosticLog(folder.newFile("log.json")),
        )
        return AccountContextAnalysisGateway(service::analyze, { cloudEnabled }, { signedIn })
    }

    private fun explanationGateway(): AccountWordExplanationGateway = AccountWordExplanationGateway(
        {
            delegateCalls += 1
            WordExplanation("definition", "meaning", listOf(WordExplanation.Example("phrase", "translation")))
        },
        { cloudEnabled },
        { signedIn },
    )

    private fun code(block: suspend () -> Unit): ContextAnalysisError? =
        (runCatching { runBlocking { block() } }.exceptionOrNull() as? ContextAnalysisException)?.error

    @Test fun cloudAnalysisOffIsMissingConfiguration() {
        cloudEnabled = false
        assertEquals(ContextAnalysisError.MISSING_CONFIGURATION, code { contextGateway().analyze(request) })
        assertEquals(0, delegateCalls)
    }

    @Test fun aGuestWithCloudAnalysisOnIsUnauthorizedBeforeAnyRequest() {
        signedIn = false
        assertEquals(ContextAnalysisError.UNAUTHORIZED, code { contextGateway().analyze(request) })
        assertEquals(ContextAnalysisError.UNAUTHORIZED, code { explanationGateway().explain(input) })
        assertEquals(0, delegateCalls)
    }

    @Test fun aSignedInAccountGetsTheResult() = runBlocking {
        val result = contextGateway().analyze(request)
        assertEquals("агитацию", result.directTranslation)
        assertEquals("definition", explanationGateway().explain(input).definition)
        assertEquals(2, delegateCalls)
    }
}
