package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NoOpLevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.learning.LearningSessionStore
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningChoicesGateway
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningSessionStore
import com.rubleuskia.foreignlanguagelearner.data.learning.PracticeSettings
import com.rubleuskia.foreignlanguagelearner.data.learning.UnavailableListeningChoicesGateway
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.UnavailableWordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.di.PracticeEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.PracticeServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/** A profile in memory: Room, a temporary DataStore and the practice stores over them. */
class PracticeTestServices(
    folder: File,
    val now: () -> Instant,
    gateway: ListeningChoicesGateway = UnavailableListeningChoicesGateway,
    cloudAnalysis: () -> Boolean = { false },
    private val words: WordExplanationGateway = UnavailableWordExplanationGateway,
) : PracticeServices {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database: ProfileDatabase = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val settings = ProfileSettings(
        PreferenceDataStoreFactory.create(scope = scope) { File(folder, "defaults.preferences_pb") },
    )
    val history = ActivityHistoryRepository(database)
    val dictionary = DictionaryStore(database, settings, NoOpLevelChangeSink, scope)
    val item: LearningItemEntity = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Book",
        mediaKind = "audio",
        mediaFilename = "media.mp3",
        transcriptFilename = "text.srt",
        duration = 60.0,
        sourceLanguageCode = "pl",
        resourceRevision = "r1",
    )
    val environment = object : PhraseAudioEnvironment {
        override fun mediaPath(itemID: UUID, filename: String): String = "Library/$itemID/$filename"
        override fun fileExists(path: String): Boolean = true
        override fun loadTrackDocument(itemID: UUID, track: LearningTrack): TranscriptDocument? = null
    }
    val learning = LearningSessionStore(database, dictionary, settings, history, clock = now, random = Random(1))
    val listening = ListeningSessionStore(database, settings, environment, gateway, { cloudAnalysis() }, Random(1))
    val practiceSettings = PracticeSettings(settings)
    val contextual = ContextualTranslationCoordinator(
        dictionary,
        { throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION) },
        scope,
    )

    override val entry: PracticeEntryPoint = object : PracticeEntryPoint {
        override fun settings() = this@PracticeTestServices.settings
        override fun dictionaryStore() = dictionary
        override fun learningSessions() = learning
        override fun listeningSessions() = listening
        override fun practiceSettings() = this@PracticeTestServices.practiceSettings
        override fun phraseAudioEnvironment() = environment
        override fun contextualTranslation() = contextual
        override fun wordExplanations() = words
    }

    init {
        runBlocking { database.learningItems().upsert(item) }
    }

    /** A translated phrase of the book, due for review unless [changed] says otherwise. */
    fun phrase(
        text: String,
        translation: String,
        level: Int = 2,
        changed: Instant? = now().minus(Duration.ofHours(200)),
        audio: Boolean = true,
    ): DictionaryEntryEntity = DictionaryEntryRecord.new(
        text = text,
        sourceItemID = item.id,
        sourceTitle = item.title,
        sourceLanguageCode = item.sourceLanguageCode,
    ).toEntity().copy(
        translationText = translation,
        translationStatusRaw = TranslationStatus.READY.rawValue,
        learningLevel = level,
        levelChangedAt = changed,
        audioStart = if (audio) 1.0 else null,
        audioEnd = if (audio) 2.0 else null,
    )

    fun insert(vararg entries: DictionaryEntryEntity) = runBlocking {
        database.dictionaryEntries().upsert(
            entries.toList(),
        )
    }

    fun close() {
        scope.cancel()
        database.close()
    }
}
