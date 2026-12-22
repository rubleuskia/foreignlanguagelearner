package com.rubleuskia.foreignlanguagelearner.core.dictionary

import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The pure half of the iOS class; the coordinator scenario needs the context analysis service and lives in phase 2. */
class LegacyTranslationCompatibilityTests {
    @Test
    fun testHistoricalDefinitionsDecodeWithoutLookupServiceOrMorphologyDatabase() {
        val json = """
        {"requestedWord":"domu","headword":"dom","resolvedFromForm":"domu",
         "partOfSpeech":"rzeczownik","meanings":[{"id":"1.1","definition":"budynek",
         "examples":["Wróciłem do domu."],"usageLabels":[]}],
         "sourceURL":"https://pl.wiktionary.org/wiki/dom?oldid=123","revisionID":123,
         "fetchedAt":"2026-09-17T12:00:00Z"}
        """.trimIndent()
        val result = SwiftJson.decode(PolishDictionaryResult.serializer(), json)
        assertEquals("domu", result.resolvedFromForm)
        assertEquals(listOf("Wróciłem do domu."), result.meanings.first().examples)
        assertEquals(123, result.revisionID)
        assertNull(result.formOfLemma, "Older cached results predate the optional lemma reference")
    }

    @Test
    fun testHistoricalDiagnosticsRemainReadableWithoutRewritingTheirFile(@TempDir directory: File) {
        val file = File(directory, PolishLookupDiagnosticLog.FILE_NAME)
        val data = """
        [{"timestamp":"2026-09-17T12:00:00Z","operation":"lookup","word":"żółć",
          "errorType":"URLError","errorDomain":"NSURLErrorDomain","errorCode":-1009,
          "message":"Offline"}]
        """.trimIndent().toByteArray()
        file.writeBytes(data)
        val log = PolishLookupDiagnosticLog(file)
        assertEquals(listOf("żółć"), log.events().map { it.word })
        assertEquals(listOf(-1009), log.events().map { it.errorCode })
        assertArrayEquals(data, file.readBytes())
        file.writeBytes("invalid".toByteArray())
        assertTrue(log.events().isEmpty())
        assertTrue(file.delete())
        assertTrue(log.events().isEmpty())
    }
}
