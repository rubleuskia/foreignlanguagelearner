package com.rubleuskia.foreignlanguagelearner.core.fixtures

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.audio.WordAudioTimingFile
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecords
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParseException
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.time.Instant
import java.util.UUID

/**
 * Every file under `Tests/Fixtures/` was written by the iOS implementation (`FixtureExportTests.swift`).
 * These tests prove the Kotlin port reads them and writes them back byte for byte.
 */
class GoldenFixtureTests {
    private val zamekID = UUID.fromString("0D5F8C1E-3C2A-4B6D-9E7F-000000000002")
    private val domID = UUID.fromString("FF00AA11-2222-4333-8444-000000000003")

    @BeforeEach
    fun requireFixtures() {
        assumeTrue(Fixtures.available, "Tests/Fixtures is empty: run FixtureExportTests.swift first.")
    }

    @Test
    fun testDictionaryV3RoundTripsByteForByte() {
        val bytes = Fixtures.bytes("dictionary/dictionary-v3.json")
        val document = DictionaryTransferService.decode(bytes)

        assertEquals(3, document.schemaVersion)
        assertEquals(listOf(zamekID, domID), document.entries.map { it.id })
        assertEquals(6, document.entries[0].source.context?.selectionUTF16?.location)
        assertEquals("Personal note with a / slash", document.entries[0].details?.userNote)
        assertEquals(listOf("castle", "dom", "zamek"), document.readingVocabulary?.words?.map { it.normalizedForm })
        assertEquals("zamek/ów", document.diagnostics?.polishDefinitionErrors?.single()?.word)
        assertTrue(String(bytes).contains("\"userNote\" : \"Personal note with a / slash\""), "Slashes stay unescaped")
        assertArrayEquals(bytes, DictionaryTransferService.encode(document))
    }

    @Test
    fun testDictionaryWithoutContextRoundTripsByteForByte() {
        val bytes = Fixtures.bytes("dictionary/dictionary-v3-without-context.json")
        val document = DictionaryTransferService.decode(bytes)

        assertTrue(document.entries.all { it.source.context == null })
        assertTrue(String(bytes).contains("\"context\" : null"), "The context key is written even when absent")
        assertArrayEquals(bytes, DictionaryTransferService.encode(document))
    }

    @Test
    fun testLegacyDictionaryVersionsStillImport() {
        val v1 = DictionaryTransferService.decode(Fixtures.bytes("dictionary/dictionary-v1.json"))
        val v2 = DictionaryTransferService.decode(Fixtures.bytes("dictionary/dictionary-v2.json"))

        assertEquals(1, v1.schemaVersion)
        assertTrue(v1.entries.all { it.details == null })
        assertEquals(Instant.parse("2026-10-17T16:29:03Z"), v1.entries[0].createdAt)
        assertEquals(2, v2.schemaVersion)
        assertNotNull(v2.entries[0].details)
        assertNull(v2.readingVocabulary)
        for (document in listOf(v1, v2)) {
            val preview = DictionaryTransferService.preview(document, DictionaryImportMode.MERGE, emptyList(), null)
            assertEquals(2, preview.additions)
            assertEquals(0, preview.vocabularyAdditions)
        }
    }

    @TestFactory
    fun testInvalidDictionaryFilesAreRejected() = TestCases.of(
        "testInvalidDictionaryFilesAreRejected",
        listOf("dictionary-wrong-format", "dictionary-unsupported-version", "dictionary-duplicate-id"),
    ) { name ->
        assertThrows(
            DictionaryTransferException::class.java,
            { DictionaryTransferService.decode(Fixtures.bytes("invalid/$name.json")) },
            name,
        )
    }

    @Test
    fun testLibraryBackupRoundTripsByteForByte() {
        val bytes = Fixtures.bytes("backup/library-backup-v1.json")
        val document = LibraryBackupService.decode(bytes)

        val book = document.books.single()
        assertEquals("Zamek i dom", book.title)
        assertEquals("two", book.lastTrackID)
        assertEquals(listOf(true, false), book.tracks.map { it.isCompleted })
        assertEquals(17, book.readingCharacterOffset)
        assertEquals(true, book.sourceLanguageLockedByHistory)
        assertEquals("lalka", book.builtinLibraryID)
        val fingerprint = SwiftJson.decode(FingerprintFixture.serializer(), Fixtures.bytes("backup/fingerprint.json"))
        assertEquals(fingerprint.fingerprint, book.fingerprint)
        assertEquals(
            fingerprint.fingerprint,
            LibraryBackupService.fingerprint(
                Fixtures.text("backup/book.txt"),
                fingerprint.audioBytes,
                fingerprint.trackIDs,
            ),
        )
        assertFalse(String(bytes).contains("Stary zamek"), "Book text never leaves the device")

        val dictionary = DictionaryTransferService.decode(document.dictionary)
        // iOS sorts exported entries by `id.uuidString`, the uppercase form.
        assertEquals(
            listOf(zamekID, UUID.fromString("33333333-3333-4333-8333-333333333333"), domID),
            dictionary.entries.map { it.id },
        )
        assertEquals(setOf("pl", "en"), document.rounds?.keys)
        assertEquals("pl", document.round?.sourceLanguage)
        assertEquals(listOf(zamekID, domID), document.rounds?.getValue("pl")?.selectedIDs)
        assertEquals(1, document.rounds?.getValue("en")?.wrongAttemptCount)
        val activity = checkNotNull(document.activity)
        // iOS writes activity in SwiftData fetch order, which is not stable, so the checks are order-free.
        assertEquals(listOf("level", "level", "time"), activity.map { it.kind }.sorted())
        val time = activity.single { it.kind == "time" }
        val levels = activity.filter { it.kind == "level" }
        assertEquals(time.date, levels.minOf { it.date }.plusMillis(250))
        assertEquals(42.5, time.seconds)
        assertEquals(1, levels.count { it.reverted })
        assertEquals("en", document.settings.interfaceLanguage)
        assertEquals("pl", document.settings.activeSourceLanguage)
        assertEquals("en", document.settings.newBookSourceLanguage)
        assertTrue(document.settings.cloudEnabled)
        assertEquals(12.5, document.settings.cooldowns[0])
        assertEquals("a".repeat(64), document.wordExplanations.single().key)

        assertArrayEquals(bytes, LibraryBackupService.encode(document))
    }

    @Test
    fun testInvalidBackupVersionIsRejected() {
        assertThrows(LibraryBackupException::class.java) {
            LibraryBackupService.decode(Fixtures.bytes("invalid/backup-unsupported-version.json"))
        }
    }

    @Test
    fun testBookPackageManifestSubtitlesAndWordTimingsAgree() {
        val transcript = Fixtures.bytes("package/transcript.txt")
        val manifest = BookManifestValidator.decode(Fixtures.bytes("package/manifest.json"), transcript)

        assertEquals(listOf("one", "two"), manifest.tracks.map { it.id })
        assertEquals("words/one.words.json", manifest.tracks[0].wordTimings)
        assertNull(manifest.tracks[1].subtitle)
        assertEquals(manifest.textMapping?.wordCount, manifest.tracks[1].textRange?.endWord)

        val document = TranscriptParser.parse(Fixtures.text("package/subtitles/one.srt"), "srt")
        assertEquals(
            listOf("Stary zamek\nstoi na wzgórzu.", "Dom jest mały, ale ciepły."),
            document.segments.map { it.text },
        )
        val timingBytes = Fixtures.bytes("package/words/one.words.json")
        val timing = WordAudioTimingFile.decode(timingBytes)
        val timed = timing.applying(document, "one", 40.0)
        assertEquals(timing.words.size, timed.wordTimings.size)
        assertArrayEquals(
            timingBytes,
            SwiftJson.encodeToBytes(WordAudioTimingFile.serializer(), timing, SwiftJson.Format.portable),
        )

        for (name in listOf("manifest-unknown-field", "manifest-path-traversal")) {
            assertThrows(
                BookManifestException::class.java,
                { BookManifestValidator.decode(Fixtures.bytes("invalid/$name.json")) },
                name,
            )
        }
    }

    @TestFactory
    fun testTranscriptsParseLikeIOS(): List<DynamicTest> {
        val test = "testTranscriptsParseLikeIOS"
        val parsed = TestCases.of(
            test,
            listOf("crlf-unicode.srt", "metadata-markup.vtt", "whitespace-blocks.srt", "plain.txt"),
        ) { name ->
            val document = TranscriptParser.parse(Fixtures.text("transcript/$name"), name.substringAfterLast('.'))
            val expected = SwiftJson.decode(
                ListSerializer(ExpectedSegment.serializer()),
                Fixtures.bytes("transcript/$name.expected.json"),
            )
            assertEquals(expected, document.segments.map { ExpectedSegment(it.start, it.end, it.text) }, name)
            for ((index, range) in document.ranges.withIndex()) {
                assertEquals(document.segments[index].text, range.substring(document.text))
            }
        }
        val rejected = TestCases.of(
            test,
            listOf("subtitles-missing-times", "subtitles-reversed", "subtitles-no-text"),
        ) { name ->
            assertThrows(
                TranscriptParseException::class.java,
                { TranscriptParser.parse(Fixtures.text("invalid/$name.srt"), "srt") },
                name,
            )
        }
        return parsed + rejected
    }

    @Test
    fun testWordExplanationCacheAndKeyMatchIOS() {
        val file = Fixtures.file("word-explanations/WordExplanations-v1.json")
        val records = WordExplanationRecords.backupRecords(file)
        assertEquals("a".repeat(64), records.single().key)
        assertEquals("Budowla obronna.", records.single().value.definition)
        // iOS writes this cache with a plain `JSONEncoder()`, whose key order is not deterministic, so the
        // contract is "both sides read each other's file", not byte equality.
        assertEquals(records, WordExplanationRecords.decode(WordExplanationRecords.encode(records)))

        val fixture = SwiftJson.decode(KeyFixture.serializer(), Fixtures.bytes("word-explanations/key.json"))
        assertEquals(fixture.key, WordExplanationRecords.key(fixture.input))
    }

    @TestFactory
    fun testContextAnalysisRequestsMatchIOSCharacterBoundaries(): List<DynamicTest> {
        val cases = SwiftJson.decode(
            ListSerializer(ContextCase.serializer()),
            Fixtures.bytes("context/context-analysis-requests.json"),
        )
        assertEquals(5, cases.size)
        return TestCases.of(
            "testContextAnalysisRequestsMatchIOSCharacterBoundaries",
            cases,
            label = { it.name },
        ) { case ->
            val request = ContextAnalysisRequestBuilder.build(
                ContextAnalysisRequestBuilder.Input(
                    subject = ContextAnalysisSubject.DictionaryEntry(zamekID),
                    revision = 1,
                    expectedSelectedText = "zamek",
                    context = SelectionContext(case.text, Utf16Range(case.location, case.length)),
                    sourceLanguage = "pl",
                    targetLanguage = "ru",
                ),
            )
            assertEquals(case.contextFragment, request.contextFragment, case.name)
            assertEquals(case.selectionLocationUTF16, request.selectionLocationUTF16, case.name)
            assertEquals(case.selectionLengthUTF16, request.selectionLengthUTF16, case.name)
            assertEquals(case.contextWasReduced, request.contextWasReduced, case.name)
            val reduced = ContextAnalysisRequestBuilder.reducing(request)
            assertEquals(case.reducedFragment, reduced.contextFragment, case.name)
            assertEquals(case.reducedLocation, reduced.selectionLocationUTF16, case.name)
        }
    }

    @Serializable
    private data class FingerprintFixture(
        val fingerprint: String,
        val audioBytes: List<Long>,
        val trackIDs: List<String>,
    )

    @Serializable
    private data class ExpectedSegment(val start: Double?, val end: Double?, val text: String)

    @Serializable
    private data class KeyFixture(val input: WordExplanationInput, val key: String)

    @Serializable
    private data class ContextCase(
        val name: String,
        val text: String,
        val location: Int,
        val length: Int,
        val contextFragment: String,
        val selectionLocationUTF16: Int,
        val selectionLengthUTF16: Int,
        val contextWasReduced: Boolean,
        val reducedFragment: String,
        val reducedLocation: Int,
    )
}
