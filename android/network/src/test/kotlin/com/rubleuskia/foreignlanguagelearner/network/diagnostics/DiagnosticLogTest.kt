package com.rubleuskia.foreignlanguagelearner.network.diagnostics

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiagnosticLogTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun logSurvivesReopenAndExportsBoundedMetadata() = runTest {
        val file = File(folder.newFolder(), "logs.json")
        val log = DiagnosticLog(file, maximumEntries = 2)
        log.record(DiagnosticLog.Entry(event = "first", error = ContextAnalysisError.TIMEOUT))
        log.record(
            DiagnosticLog.Entry(
                event = "second",
                error = ContextAnalysisError.DECODING_FAILURE,
                httpStatus = 200,
                serverCode = "INVALID_OUTPUT",
            ),
        )
        log.record(DiagnosticLog.Entry(event = "third", error = ContextAnalysisError.INVALID_OUTPUT))
        val data = DiagnosticLog(file).export()
        val entries = SwiftJson.decode(ListSerializer(DiagnosticLog.Entry.serializer()), data)
        assertEquals(listOf("second", "third"), entries.map { it.event })
        assertEquals(ContextAnalysisError.DECODING_FAILURE, entries.first().error)
        assertEquals(200, entries.first().httpStatus)
        // The wire shape under test: the only place the test looks at untyped JSON.
        val objects = Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
        val allowed = setOf("timestamp", "event", "error", "requestID", "httpStatus", "serverCode")
        assertTrue(objects.all { allowed.containsAll(it.keys) })
        assertTrue(data.toString(Charsets.UTF_8).startsWith("[\n  {\n    \"error\" : \"decodingFailure\","))
    }

    @Test fun unreadableLogFromAnotherBuildIsReplacedByNewEntries() = runTest {
        val file = File(folder.newFolder(), "logs.json")
        file.writeText("""[{"timestamp":0,"event":"old","error":"personalKeyRequired"}]""")
        val log = DiagnosticLog(file)
        log.record(DiagnosticLog.Entry(event = "new", error = ContextAnalysisError.TIMEOUT))
        val entries = SwiftJson.decode(ListSerializer(DiagnosticLog.Entry.serializer()), log.export())
        assertEquals(listOf("new"), entries.map { it.event })
    }
}
