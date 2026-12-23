package com.rubleuskia.foreignlanguagelearner.data.learning

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ListeningChoices
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.ListeningMisses
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.TestDatabases
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID
import kotlin.random.Random

/** Listening cards over Room: audio and translation gates, offline distractors, generated choices, misses. */
@RunWith(RobolectricTestRunner::class)
class ListeningSessionStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var database: ProfileDatabase
    private lateinit var settings: ProfileSettings
    private val item = TestEntries.item()
    private var cloud = false
    private var gateway =
        ListeningChoicesGateway { throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION) }

    /** Every media file exists, as `TestAudioEnvironment` in the core tests. */
    private val environment = object : PhraseAudioEnvironment {
        override fun mediaPath(itemID: UUID, filename: String): String = "Library/$itemID/$filename"
        override fun fileExists(path: String): Boolean = true
        override fun loadTrackDocument(itemID: UUID, track: LearningTrack): TranscriptDocument? = null
    }

    @Before
    fun open() {
        database = TestDatabases.inline()
        settings = ProfileSettings(
            PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "ProfileDefaults.preferences_pb") },
        )
        runBlocking { database.learningItems().upsert(item) }
    }

    @After
    fun close() {
        scope.cancel()
        database.close()
    }

    private fun store() = ListeningSessionStore(database, settings, environment, {
        gateway.choices(it)
    }, { cloud }, Random(1))

    private fun entry(text: String, translation: String?, audio: Boolean = true): DictionaryEntryEntity =
        TestEntries.entry(text, item).copy(
            translationText = translation,
            translationStatusRaw = TranslationStatus.READY.rawValue,
            audioStart = if (audio) 1.0 else null,
            audioEnd = if (audio) 2.0 else null,
        )

    @Test
    fun prepareKeepsTranslatedPhrasesWithAudioAndBuildsThreeDistractorsEach() = runBlocking {
        val phrases = (1..4).map { entry("fraza $it", "перевод $it") }
        val silent = entry("cicho", "тихо", audio = false)
        val raw = entry("surowe", null)
        database.dictionaryEntries().upsert(phrases + silent + raw)

        val cards = store().prepare("pl")
        assertEquals(phrases.map { it.id }.toSet(), cards.map { it.entryID }.toSet())
        cards.forEach { card ->
            assertEquals(3, card.localDistractors.size)
            assertTrue(card.answer !in card.localDistractors)
            // Distractors come from every translated phrase, with or without audio.
            assertTrue(card.localDistractors.all { it.startsWith("перевод") || it == "тихо" })
        }
        assertTrue(store().prepare("en").isEmpty())
    }

    @Test
    fun prepareCapsTheRoundAtTenCards() = runBlocking {
        database.dictionaryEntries().upsert((1..14).map { entry("fraza $it", "перевод $it") })
        assertEquals(ListeningSessionStore.CARD_LIMIT, store().prepare("pl").size)
    }

    @Test
    fun optionsComeFromTheGatewayWhenCloudIsOnAndFallBackToLocalOnes() = runBlocking {
        database.dictionaryEntries().upsert((1..4).map { entry("fraza $it", "перевод $it") })
        val store = store()
        val card = store.prepare("pl").first()

        val offline = store.options(card) as ListeningOptions.Ready
        assertEquals(card.answer, offline.correct)
        assertEquals((listOf(card.answer) + card.localDistractors).toSet(), offline.options.toSet())

        cloud = true
        val failed = store.options(card) as ListeningOptions.Ready
        assertEquals(offline.options.toSet(), failed.options.toSet())

        gateway = ListeningChoicesGateway { ListeningChoices(it.dictionaryTranslation, listOf("а", "б", "в", "г")) }
        val generated = store.options(card) as ListeningOptions.Ready
        assertEquals(card.answer, generated.correct)
        assertEquals(setOf(card.answer, "а", "б", "в", "г"), generated.options.toSet())
    }

    @Test
    fun tooFewTranslationsLeaveTheCardWithoutOptions() = runBlocking {
        database.dictionaryEntries().upsert((1..2).map { entry("fraza $it", "перевод $it") })
        val store = store()
        val card = store.prepare("pl").first()
        assertEquals(1, card.localDistractors.size)
        assertEquals(ListeningOptions.Unavailable, store.options(card))
    }

    @Test
    fun aMissIsRecordedUnderTheIosKey() = runBlocking {
        val entry = entry("fraza", "перевод")
        database.dictionaryEntries().upsert(entry)
        store().recordMiss(entry.id)
        assertEquals(setOf(entry.id), ListeningMisses.ids(PreferenceSnapshot.of(settings.store)))
    }
}
