package com.rubleuskia.foreignlanguagelearner.core.dictionary

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.audio.TestAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.audio.legacyItem
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.array
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.obj
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.replacing
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.with
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.time.Instant
import java.util.UUID

/**
 * The dictionary transfer half of the iOS `DictionaryFeatureTests`: export, validation and the three
 * import modes as pure plans. The SwiftData persistence around `apply` belongs to the data layer.
 */
class DictionaryFeatureTests {
    private fun exported(vararg entries: DictionaryEntryRecord, includeContext: Boolean = true): ByteArray =
        DictionaryTransferService.export(entries.toList(), includeContext = includeContext)

    private fun decoded(vararg entries: DictionaryEntryRecord): DictionaryTransferDocument =
        DictionaryTransferService.decode(exported(*entries))

    @Test
    fun testDictionaryJSONRoundTripAndTranslationOnlyImport() {
        val item = legacyItem(title = "Story", mediaFilename = "media.m4a", duration = 10.0)
        val entry = DictionaryEntryRecord.new(
            text = "dzień dobry",
            sourceItemID = item.id,
            sourceTitle = item.title,
            sourceLanguageCode = "pl",
            segmentIndex = 0,
            contextText = "Powiedział: dzień dobry.",
            contextSelectionLocation = 12,
            contextSelectionLength = 11,
        ).copy(
            sourceTrackID = "chapter-2",
            audioStart = 3.0,
            audioEnd = 4.0,
            translationText = "добрый день",
            translationStatus = TranslationStatus.READY,
            translationOriginRaw = TranslationOrigin.MANUAL.rawValue,
            learningLevel = 3,
        )

        val decoded = decoded(entry)
        assertEquals(1, decoded.entries.size)
        assertEquals("добрый день", decoded.entries[0].translation.baseText)
        assertEquals(12, decoded.entries[0].source.context?.selectionUTF16?.location)

        val source = decoded.entries[0]
        val improved = DictionaryTransferDocument.Entry(
            id = source.id,
            text = source.text,
            sourceLanguage = source.sourceLanguage,
            targetLanguage = source.targetLanguage,
            translation = source.translation.copy(text = "добрый день!"),
            learningLevel = 1,
            createdAt = source.createdAt,
            source = source.source,
        )
        val document = DictionaryTransferDocument(
            decoded.format,
            decoded.schemaVersion,
            Instant.now(),
            listOf(improved),
        )
        val preview = DictionaryTransferService.preview(document, DictionaryImportMode.TRANSLATIONS, listOf(entry))
        assertEquals(1, preview.translationChanges)
        assertEquals(0, preview.conflicts)
        val plan = DictionaryTransferService.plan(preview, listOf(entry))

        assertTrue(plan.inserted.isEmpty())
        val updated = plan.updated.single()
        assertEquals("добрый день!", updated.translationText)
        assertEquals(TranslationOrigin.IMPORTED, updated.translationOrigin)
        assertEquals(3, updated.learningLevel, "Translation-only imports preserve learning progress")
        assertEquals("chapter-2", updated.sourceTrackID)
        assertEquals(3.0, updated.audioStart)
        assertEquals(4.0, updated.audioEnd)
        assertEquals(1, updated.translationRevision)
    }

    @Test
    fun testDictionaryExportIncludesPolishLookupDiagnostics() {
        val event = PolishLookupDiagnosticEvent(
            timestamp = Instant.ofEpochSecond(123),
            operation = "lookup",
            word = "żółć",
            preferredLemma = null,
            entryID = UUID.randomUUID(),
            errorType = "URLError",
            errorDomain = "NSURLErrorDomain",
            errorCode = -1009,
            message = "Offline",
        )

        val data = DictionaryTransferService.export(
            emptyList(),
            includeContext = false,
            diagnosticEvents = listOf(event),
        )
        val decoded = DictionaryTransferService.decode(data)

        assertEquals(listOf(event), decoded.diagnostics?.polishDefinitionErrors)
        assertFalse(decoded.diagnostics?.appVersion.isNullOrEmpty())
        assertFalse(decoded.diagnostics?.operatingSystem.isNullOrEmpty())
    }

    @Test
    fun testExportWritesExplicitNullsForLLMRoundTrip() {
        val item = legacyItem(title = "Story", mediaFilename = "media.m4a", duration = 10.0)
        val entry = DictionaryEntryRecord.new("zamek", item.id, item.title, "pl")
        val data = exported(entry)
        val json = data.toString(Charsets.UTF_8)

        assertTrue(json.contains("\"text\" : null"))
        assertTrue(json.contains("\"baseText\" : null"))
        assertTrue(json.contains("\"context\" : null"))
        assertTrue(json.contains("\"levelChangedAt\" : \"0001-01-01T00:00:00.000Z\""))
        assertFalse(json.contains("\"segmentIndex\""), "Optionals outside translation and context stay omitted")
        DictionaryTransferService.decode(data)
    }

    @Test
    fun testManualBackupValidationAndRollback() {
        val (_, entry) = backupFixture()
        val halfOpen = entry.copy(manualAudioStart = 1.8, manualAudioEnd = null)
        assertThrows(DictionaryTransferException::class.java) { exported(halfOpen) }
        val reversed = entry.copy(manualAudioStart = 1.8, manualAudioEnd = 1.0)
        assertThrows(DictionaryTransferException::class.java) { exported(reversed) }
        val old = decoded(entry.copy(manualAudioStart = null, manualAudioEnd = null))
        assertNull(old.entries.first().details?.manualAudioStart)
        assertNull(old.entries.first().details?.manualAudioEnd)
    }

    private fun backupFixture(): Pair<PhraseAudioSourceResolver.ItemSnapshot, DictionaryEntryRecord> {
        val item = legacyItem(
            title = "Backup story",
            mediaFilename = "",
            duration = 10.0,
            tracks = listOf(
                LearningTrack(id = "chapter-1", title = "Chapter 1", mediaFilename = "audio/1.mp3", duration = 10.0),
            ),
        )
        val entry = DictionaryEntryRecord.new(
            text = "zamek",
            sourceItemID = item.id,
            sourceTitle = item.title,
            sourceLanguageCode = "pl",
            segmentIndex = 2,
            contextText = "To jest zamek.",
            contextSelectionLocation = 8,
            contextSelectionLength = 5,
            audioStart = 2.0,
            audioEnd = 3.0,
            sourceTrackID = "chapter-1",
        ).copy(
            translationText = "замок",
            translationOriginRaw = TranslationOrigin.OPEN_AI.rawValue,
            translationStatus = TranslationStatus.READY,
            createdAt = Instant.ofEpochMilli(100_125),
            translationUpdatedAt = Instant.ofEpochMilli(101_250),
            learningLevel = 3,
            contextSelectedTranslationText = "старый замок",
            contextTranslationText = "zamek — zamek — замок, крепость",
            contextAnalysisUpdatedAt = Instant.ofEpochMilli(102_500),
            wordHelpUpdatedAt = Instant.ofEpochMilli(103_750),
            wordHelpItems = listOf(
                WordHelpItem(
                    sourceText = "zamek",
                    translationText = "замок",
                    isGrammarWord = false,
                    polishDictionaryResult = PolishDictionaryResult(
                        requestedWord = "zamek",
                        headword = "zamek",
                        partOfSpeech = "rzeczownik",
                        meanings = listOf(PolishDictionaryMeaning("1", "budowla", listOf("Stary zamek."), emptyList())),
                        sourceURL = "https://pl.wiktionary.org/wiki/zamek",
                        revisionID = 12,
                        fetchedAt = Instant.ofEpochMilli(104_125),
                        formOfLemma = "zamek",
                    ),
                ),
            ),
            selectedSenseText = "крепость",
            userNote = "Здесь речь о здании.",
        )
        return item to entry
    }

    private fun complete(entry: DictionaryEntryRecord): DictionaryEntryRecord = entry.copy(
        phraseAudioStart = 1.0,
        phraseAudioEnd = 5.0,
        manualPhraseAudioStart = 0.5,
        manualPhraseAudioEnd = 5.5,
        manualAudioStart = 1.85,
        manualAudioEnd = 3.2,
        levelChangedAt = Instant.ofEpochSecond(1_700_000_000),
    )

    @Test
    fun testCompleteBackupRestoresAfterPersistentReopenAndKeepsAudioIdentity() {
        val (item, fixture) = backupFixture()
        val original = complete(fixture)
        val document = decoded(original)
        assertEquals(3, document.schemaVersion)
        val preview = DictionaryTransferService.preview(document, DictionaryImportMode.RESTORE, emptyList())
        assertEquals(1, preview.additions)
        val plan = DictionaryTransferService.plan(preview, emptyList())
        assertTrue(plan.pendingIDs.isEmpty())
        assertTrue(plan.updated.isEmpty())

        val restored = plan.inserted.single()
        assertEquals(original, restored.copy(translationRevision = 0, contextAnalysisRevision = 0))
        assertEquals(TranslationOrigin.OPEN_AI, restored.translationOrigin)
        assertEquals(TranslationStatus.READY, restored.translationStatus)
        assertEquals("chapter-1", restored.sourceTrackID)
        assertEquals(2, restored.segmentIndex)
        assertEquals(1.85, restored.manualAudioStart)
        assertEquals(3.2, restored.manualAudioEnd)
        assertEquals(0.5, restored.manualPhraseAudioStart)
        assertEquals(5.5, restored.manualPhraseAudioEnd)
        val environment = TestAudioEnvironment()
        assertNull(PhraseAudioSourceResolver.resolve(restored.phraseAudioEntry(), emptyList(), environment))
        val source = PhraseAudioSourceResolver.resolve(restored.phraseAudioEntry(), listOf(item), environment)
        assertEquals(1.85..3.2, source?.identity?.range)
        assertEquals("chapter-1", source?.identity?.trackID)

        val repeated = DictionaryTransferService.preview(document, DictionaryImportMode.RESTORE, listOf(restored))
        val again = DictionaryTransferService.plan(repeated, listOf(restored))
        assertTrue(again.inserted.isEmpty())
        assertEquals(1, again.updated.size)
        val reexported = decoded(restored)
        assertEquals(original.wordHelpItems, reexported.entries.first().details?.wordHelpItems)
    }

    @Test
    fun testRestoreReplacesDetailsEvenWhenTranslationIsUnchangedButMergePreservesLocalData() {
        val (_, entry) = backupFixture()
        val document = decoded(entry)
        val local = entry.copy(learningLevel = 1, userNote = "Changed locally", contextTranslationText = null)
        val merge = DictionaryTransferService.preview(document, DictionaryImportMode.MERGE, listOf(local))
        assertEquals(1, merge.unchanged)
        assertTrue(DictionaryTransferService.plan(merge, listOf(local)).updated.isEmpty())

        val restore = DictionaryTransferService.preview(document, DictionaryImportMode.RESTORE, listOf(local))
        assertEquals(1, restore.restorations)
        val restored = DictionaryTransferService.plan(restore, listOf(local)).updated.single()
        assertEquals("Здесь речь о здании.", restored.userNote)
        assertEquals(3, restored.learningLevel)
        assertNotNull(restored.contextTranslationText)

        val renamed = local.copy(text = "different identity")
        val conflict = DictionaryTransferService.preview(document, DictionaryImportMode.RESTORE, listOf(renamed))
        assertEquals(1, conflict.conflicts)
        val untouched = DictionaryTransferService.plan(conflict, listOf(renamed))
        assertTrue(untouched.updated.isEmpty() && untouched.inserted.isEmpty())
    }

    @Test
    fun testLegacyBackupStillRestoresAndPreservesTranslationOrigin() {
        val (_, fixture) = backupFixture()
        val original = complete(fixture)
        val root = JsonMutation.parse(exported(original))
        val entries = root.array("entries")
        val legacyEntry = entries[0].let { it as kotlinx.serialization.json.JsonObject }
            .with("details", null)
            .with("createdAt", JsonPrimitive("2026-10-17T16:29:03Z"))
        val legacy = root
            .with("schemaVersion", JsonPrimitive(1))
            .with("readingVocabulary", null)
            .with("exportedAt", JsonPrimitive("2026-10-17T19:03:54Z"))
            .with("entries", entries.replacing(0, legacyEntry))
        val document = DictionaryTransferService.decode(JsonMutation.bytes(legacy))
        assertEquals(1, document.schemaVersion)
        assertEquals(Instant.parse("2026-10-17T19:03:54Z"), document.exportedAt)

        val preview = DictionaryTransferService.preview(document, DictionaryImportMode.MERGE, emptyList())
        val restored = DictionaryTransferService.plan(preview, emptyList()).inserted.single()
        assertEquals(TranslationOrigin.OPEN_AI, restored.translationOrigin)
        assertEquals(3, restored.learningLevel)
        assertEquals(original.levelChangedAt, restored.levelChangedAt)
        assertEquals(Instant.parse("2026-10-17T16:29:03Z"), restored.createdAt)
        assertEquals(original.contextText, restored.contextText)
        assertNull(restored.contextTranslationText)
        assertNull(restored.audioStart)
        assertEquals(TranslationStatus.READY, restored.translationStatus)
    }

    @TestFactory
    fun testBackupRejectsIncompleteAndInvalidAudioMetadata(): List<DynamicTest> {
        val (_, entry) = backupFixture()
        val root = JsonMutation.parse(exported(entry))
        val name = "testBackupRejectsIncompleteAndInvalidAudioMetadata"
        return TestCases.of(
            name,
            listOf(
                "missing-details",
                "partial-audio",
                "reversed-audio",
                "negative-index",
                "overflow-context",
            ),
        ) { mutation ->
            val entries = root.array("entries")
            val first = entries[0] as kotlinx.serialization.json.JsonObject
            val details = first.obj("details")
            val changedEntry = when (mutation) {
                "missing-details" -> first.with("details", null)
                "partial-audio" -> first.with("details", details.with("audioEnd", null))
                "reversed-audio" -> first.with("details", details.with("audioEnd", JsonPrimitive(1)))
                "negative-index" -> first.with("details", details.with("segmentIndex", JsonPrimitive(-1)))
                else -> {
                    val source = first.obj("source")
                    val context = source.obj("context").with(
                        "selectionUTF16",
                        buildJsonObject {
                            put("location", 1)
                            put("length", Long.MAX_VALUE)
                        },
                    )
                    first.with("source", source.with("context", context))
                }
            }
            val changed = root.with("entries", entries.replacing(0, changedEntry))
            assertThrows(
                DictionaryTransferException::class.java,
                { DictionaryTransferService.decode(JsonMutation.bytes(changed)) },
                mutation,
            )
        } + TestCases.named(
            name,
            "export refuses partial audio" to {
                assertThrows(DictionaryTransferException::class.java) { exported(entry.copy(audioEnd = 1.0)) }
            },
        )
    }

    @Test
    fun testRestoreRequeuesInterruptedTranslationAndPreservesUntranslatedNotes() {
        val (_, fixture) = backupFixture()
        val entry = fixture.copy(translationText = null, translationStatus = TranslationStatus.TRANSLATING)
        val document = decoded(entry)
        val preview = DictionaryTransferService.preview(document, DictionaryImportMode.RESTORE, emptyList())
        val plan = DictionaryTransferService.plan(preview, emptyList())
        assertEquals(1, plan.pendingIDs.size)
        val pending = plan.inserted.single()
        assertEquals(pending.id, plan.pendingIDs.single())
        assertEquals(TranslationStatus.PENDING, pending.translationStatus)
        assertEquals(entry.userNote, pending.userNote)
        assertNull(pending.translationOrigin)
    }

    /** R4-AND1-01: what one device can translate says nothing about the device that reads the file. */
    @Test
    fun aCopyCarriesNoTranslationStatusOfTheDeviceThatWroteIt() {
        val item = legacyItem(title = "Story", mediaFilename = "media.m4a", duration = 10.0)
        val entries = TranslationStatus.entries.map {
            DictionaryEntryRecord.new("zamek", item.id, item.title, "pl")
                .copy(translationStatus = it, translationErrorCode = "unsupportedLanguagePair")
        }

        val written = decoded(*entries.toTypedArray()).entries.map { it.details!! }

        assertEquals(TranslationStatus.entries.map { TranslationStatus.PENDING }, written.map { it.translationStatus })
        assertEquals(emptyList<String>(), written.mapNotNull { it.translationErrorCode })
    }

    /** R4-AND1-01: a copy whose writer did record its own status, such as an iPhone without Apple's translation. */
    @TestFactory
    fun aRestoredPhraseWithoutATranslationIsTranslatedAnew(): List<DynamicTest> {
        val item = legacyItem(title = "Story", mediaFilename = "media.m4a", duration = 10.0)
        val local = DictionaryEntryRecord.new("zamek", item.id, item.title, "pl")
        return TestCases.of("status", TranslationStatus.entries, label = { it.rawValue }) { status ->
            val document = decoded(local)
            val incoming = document.entries.single()
            val details = incoming.details!!.copy(
                translationStatus = status,
                translationErrorCode = "unsupportedLanguagePair",
            )
            val copy = document.copy(entries = listOf(incoming.copy(details = details)))
            val unsupported = local.copy(translationStatus = TranslationStatus.UNSUPPORTED)
            for (existing in listOf(emptyList(), listOf(unsupported))) {
                val preview = DictionaryTransferService.preview(copy, DictionaryImportMode.RESTORE, existing)
                val plan = DictionaryTransferService.plan(preview, existing)
                val restored = (plan.updated + plan.inserted).single()
                assertEquals(TranslationStatus.PENDING, restored.translationStatus)
                assertNull(restored.translationErrorCode)
                assertEquals(listOf(local.id), plan.pendingIDs)
            }
        }
    }

    @TestFactory
    fun testDecodeRejectsForeignFormatsVersionsDuplicatesAndOversizedFiles(): List<DynamicTest> {
        val (_, entry) = backupFixture()
        val root = JsonMutation.parse(exported(entry))
        val errors = mapOf(
            root.with("format", JsonPrimitive("other")) to DictionaryTransferError.InvalidFormat,
            root.with("schemaVersion", JsonPrimitive(4)) to DictionaryTransferError.UnsupportedVersion,
            root.with("entries", kotlinx.serialization.json.JsonArray(listOf(root.array("entries")[0], root.array("entries")[0]))) to
                DictionaryTransferError.DuplicateID,
        )
        val name = "testDecodeRejectsForeignFormatsVersionsDuplicatesAndOversizedFiles"
        return TestCases.of(name, errors.entries.toList(), label = { it.value.toString() }) { (document, error) ->
            val thrown = assertThrows(
                DictionaryTransferException::class.java,
            ) { DictionaryTransferService.decode(JsonMutation.bytes(document)) }
            assertEquals(error, thrown.error)
        } + TestCases.named(
            name,
            "oversized file" to {
                val tooLarge = assertThrows(DictionaryTransferException::class.java) {
                    DictionaryTransferService.decode(ByteArray(DictionaryTransferService.MAXIMUM_BYTES_V3 + 1))
                }
                assertEquals(DictionaryTransferError.TooLarge, tooLarge.error)
            },
            "unreadable file" to {
                val unreadable = assertThrows(
                    DictionaryTransferException::class.java,
                ) { DictionaryTransferService.decode("nope".toByteArray()) }
                assertTrue(unreadable.error is DictionaryTransferError.InvalidEntry)
            },
        )
    }

    @Test
    fun testEntriesExportSortedByUppercaseIdentifierWithUnescapedSlashes() {
        val (_, entry) = backupFixture()
        val ids = listOf(
            "ffffffff-0000-0000-0000-000000000000",
            "00000000-0000-0000-0000-000000000001",
            "aaaaaaaa-0000-0000-0000-000000000000",
        )
        val entries = ids.map { entry.copy(id = UUID.fromString(it)) }
        val json = exported(*entries.toTypedArray()).toString(Charsets.UTF_8)
        val decoded = DictionaryTransferService.decode(json.toByteArray())
        assertEquals(ids.sorted().map { UUID.fromString(it) }, decoded.entries.map { it.id })
        assertTrue(json.contains("\"id\" : \"AAAAAAAA-0000-0000-0000-000000000000\""))
        assertTrue(json.contains("https://pl.wiktionary.org/wiki/zamek"))
        assertFalse(json.contains("\\/"))
        assertTrue(json.contains("\"createdAt\" : \"1970-01-01T00:01:40.125Z\""))
    }
}
