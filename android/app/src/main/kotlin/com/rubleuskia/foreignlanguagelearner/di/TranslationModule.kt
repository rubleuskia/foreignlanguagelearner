package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScoped
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.LevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NoOpLevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.dictionary.ProfilePhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationSession
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextAnalysisGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.DictionaryTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageModelDownloads
import com.rubleuskia.foreignlanguagelearner.data.translation.MlKitTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.OnDeviceTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCache
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.UnavailableContextAnalysisGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.UnavailableWordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Translation bindings that outlive a profile: ML Kit on-device translation, and the contextual and word
 * explanation gateways. The account client of the `network` module replaces the unavailable gateways in a
 * follow-up PR; the activity phase replaces the no-op level sink.
 */
@Module
@InstallIn(SingletonComponent::class)
object TranslationModule {
    @Provides
    @Singleton
    fun onDeviceTranslator(): OnDeviceTranslator = MlKitTranslator()

    @Provides
    @Singleton
    fun contextAnalysisGateway(): ContextAnalysisGateway = UnavailableContextAnalysisGateway

    @Provides
    @Singleton
    fun wordExplanationGateway(): WordExplanationGateway = UnavailableWordExplanationGateway

    @Provides
    @Singleton
    fun levelChangeSink(): LevelChangeSink = NoOpLevelChangeSink

    @Provides
    @Singleton
    fun bookAutoTranslationSession(): BookAutoTranslationSession = BookAutoTranslationSession()
}

/** The dictionary store and the coordinators of one profile; the profile's scope runs their workers. */
@Module
@InstallIn(ProfileComponent::class)
object ProfileTranslationModule {
    @Provides
    @ProfileScoped
    fun dictionaryStore(
        database: ProfileDatabase,
        settings: ProfileSettings,
        levelChanges: LevelChangeSink,
        scope: CoroutineScope,
    ): DictionaryStore = DictionaryStore(database, settings, levelChanges, scope)

    @Provides
    @ProfileScoped
    fun dictionaryTranslation(
        database: ProfileDatabase,
        translator: OnDeviceTranslator,
        scope: CoroutineScope,
    ): DictionaryTranslationCoordinator =
        DictionaryTranslationCoordinator(database.dictionaryEntries(), database.learningItems(), translator, scope)

    @Provides
    @ProfileScoped
    fun modelDownloads(translator: OnDeviceTranslator, scope: CoroutineScope): LanguageModelDownloads =
        LanguageModelDownloads(translator, scope)

    @Provides
    @ProfileScoped
    fun contextualTranslation(
        store: DictionaryStore,
        gateway: ContextAnalysisGateway,
        scope: CoroutineScope,
    ): ContextualTranslationCoordinator = ContextualTranslationCoordinator(store, gateway, scope)

    @Provides
    @ProfileScoped
    fun bookAutoTranslation(
        database: ProfileDatabase,
        vocabulary: ReadingVocabularyStore,
        gateway: ContextAnalysisGateway,
        session: BookAutoTranslationSession,
        scope: CoroutineScope,
    ): BookAutoTranslationCoordinator = BookAutoTranslationCoordinator(database, vocabulary, gateway, session, scope)

    @Provides
    @ProfileScoped
    fun selectionTranslations(
        store: DictionaryStore,
        gateway: ContextAnalysisGateway,
        translation: DictionaryTranslationCoordinator,
        translator: OnDeviceTranslator,
        scope: CoroutineScope,
    ): SelectionTranslationCache = SelectionTranslationCache { preview ->
        SelectionTranslationCoordinator(preview, store, gateway, translation, translator, scope)
    }

    @Provides
    @ProfileScoped
    fun phraseAudioEnvironment(paths: LibraryPaths): PhraseAudioEnvironment = ProfilePhraseAudioEnvironment(paths)
}

/** The profile-scoped translation objects, for view models and the reader. */
@EntryPoint
@InstallIn(ProfileComponent::class)
interface TranslationEntryPoint {
    fun dictionaryStore(): DictionaryStore

    fun dictionaryTranslation(): DictionaryTranslationCoordinator

    fun modelDownloads(): LanguageModelDownloads

    fun contextualTranslation(): ContextualTranslationCoordinator

    fun bookAutoTranslation(): BookAutoTranslationCoordinator

    fun selectionTranslations(): SelectionTranslationCache

    fun phraseAudioEnvironment(): PhraseAudioEnvironment

    fun wordExplanations(): WordExplanationGateway
}

/** [ProfileServices] for the translation entry point: the active profile's dictionary and coordinators. */
@Singleton
class TranslationServices @Inject constructor(private val manager: ProfileScopeManager) {
    val entry: TranslationEntryPoint
        get() {
            val active = checkNotNull(manager.active.value) { "No profile is open" }
            return EntryPoints.get(active.component, TranslationEntryPoint::class.java)
        }
}
