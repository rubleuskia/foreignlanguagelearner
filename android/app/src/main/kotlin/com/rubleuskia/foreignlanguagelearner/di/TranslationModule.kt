package com.rubleuskia.foreignlanguagelearner.di

import android.content.Context
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationRequest
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionAnswer
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityLevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScoped
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.LevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.dictionary.ProfilePhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.BookTranslationGateways
import com.rubleuskia.foreignlanguagelearner.data.translation.CachingSentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.ConnectivityNetworkMeter
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextAnalysisGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.DictionaryTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageModelDownloads
import com.rubleuskia.foreignlanguagelearner.data.translation.MlKitTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.NetworkMeter
import com.rubleuskia.foreignlanguagelearner.data.translation.OnDeviceTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.PageTranslationGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCache
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.SentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.network.translation.AccountTranslationClient
import com.rubleuskia.foreignlanguagelearner.network.translation.CloudAnalysisAvailability
import com.rubleuskia.foreignlanguagelearner.network.translation.ContextAnalysisService
import com.rubleuskia.foreignlanguagelearner.network.translation.WordExplanationService
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The account backend behind the dictionary's cloud gateways. Cloud analysis switched off surfaces as
 * `missingConfiguration` from the `network` services themselves; a guest profile with cloud analysis on is refused
 * here as `unauthorized` before any request is queued, the case `needsSetup` of the coordinators and the "Learn how"
 * toast of the reader expect. Everything else, including a cloud session that ended, comes back from the client.
 */
class AccountContextAnalysisGateway(
    private val delegate: ContextAnalysisGateway,
    private val availability: CloudAnalysisAvailability,
    private val presence: AccountPresence,
) : ContextAnalysisGateway {
    override suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult {
        requireAccount(availability, presence)
        return delegate.analyze(request)
    }
}

class AccountWordExplanationGateway(
    private val delegate: WordExplanationGateway,
    private val availability: CloudAnalysisAvailability,
    private val presence: AccountPresence,
) : WordExplanationGateway {
    override suspend fun explain(input: WordExplanationInput): WordExplanation {
        requireAccount(availability, presence)
        return delegate.explain(input)
    }
}

/** "Ask about the sentence" over the account client, gated like the other cloud calls (`docs/PARALLEL_TEXT.md` §4). */
class AccountSentenceQuestionGateway(
    private val delegate: SentenceQuestionGateway,
    private val availability: CloudAnalysisAvailability,
    private val presence: AccountPresence,
) : SentenceQuestionGateway {
    override suspend fun ask(request: SentenceQuestionRequest): SentenceQuestionAnswer {
        if (!availability.isEnabled()) throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
        requireAccount(availability, presence)
        return delegate.ask(request)
    }
}

/**
 * The page requests of the parallel text over the account client, gated like the other cloud calls: the worker of the
 * book is serial itself, so they do not wait in the queue of the single requests.
 */
class AccountPageTranslationGateway(
    private val delegate: PageTranslationGateway,
    private val availability: CloudAnalysisAvailability,
    private val presence: AccountPresence,
) : PageTranslationGateway {
    override suspend fun translate(request: PageTranslationRequest): List<String> {
        if (!availability.isEnabled()) throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
        requireAccount(availability, presence)
        return delegate.translate(request)
    }
}

private fun requireAccount(availability: CloudAnalysisAvailability, presence: AccountPresence) {
    if (availability.isEnabled() && !presence.isSignedIn()) {
        throw ContextAnalysisException(
            ContextAnalysisError.UNAUTHORIZED,
        )
    }
}

/**
 * Translation bindings that outlive a profile: ML Kit on-device translation and the contextual and word explanation
 * gateways over the `network` module's `ContextAnalysisService` (one active request, one pending, the diagnostics
 * log) and `WordExplanationService` (the 200-record cache).
 */
@Module
@InstallIn(SingletonComponent::class)
object TranslationModule {
    @Provides
    @Singleton
    fun onDeviceTranslator(): OnDeviceTranslator = MlKitTranslator()

    @Provides
    @Singleton
    fun contextAnalysisGateway(
        service: ContextAnalysisService,
        availability: CloudAnalysisAvailability,
        presence: AccountPresence,
    ): ContextAnalysisGateway = AccountContextAnalysisGateway(service::analyze, availability, presence)

    @Provides
    @Singleton
    fun wordExplanationGateway(
        service: WordExplanationService,
        availability: CloudAnalysisAvailability,
        presence: AccountPresence,
    ): WordExplanationGateway = AccountWordExplanationGateway(service::explain, availability, presence)

    @Provides
    @Singleton
    fun sentenceQuestionGateway(
        client: AccountTranslationClient,
        availability: CloudAnalysisAvailability,
        presence: AccountPresence,
    ): SentenceQuestionGateway =
        CachingSentenceQuestionGateway(AccountSentenceQuestionGateway(client::askSentence, availability, presence))

    @Provides
    @Singleton
    fun pageTranslationGateway(
        client: AccountTranslationClient,
        availability: CloudAnalysisAvailability,
        presence: AccountPresence,
    ): PageTranslationGateway = AccountPageTranslationGateway(client::translatePage, availability, presence)

    /** "Translate ahead" prefetches on unmetered networks only. */
    @Provides
    @Singleton
    fun networkMeter(@ApplicationContext context: Context): NetworkMeter = ConnectivityNetworkMeter(context)
}

/** The dictionary store and the coordinators of one profile; the profile's scope runs their workers. */
@Module
@InstallIn(ProfileComponent::class)
object ProfileTranslationModule {
    /** Level changes go to the activity history of the same profile (`ActivityHistory.levelChange`). */
    @Provides
    @ProfileScoped
    fun levelChangeSink(history: ActivityHistoryRepository): LevelChangeSink = ActivityLevelChangeSink(history)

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

    /** The coordinator's own dependencies, one each; the provider mirrors its constructor. */
    @Suppress("LongParameterList")
    @Provides
    @ProfileScoped
    fun bookAutoTranslation(
        database: ProfileDatabase,
        vocabulary: ReadingVocabularyStore,
        pages: PageTranslationGateway,
        sentences: ContextAnalysisGateway,
        settings: DeviceSettings,
        profile: ProfileSettings,
        network: NetworkMeter,
        scope: CoroutineScope,
    ): BookAutoTranslationCoordinator = BookAutoTranslationCoordinator(
        database,
        vocabulary,
        BookTranslationGateways(pages, sentences),
        settings,
        network,
        scope,
        // A newer answer about the account with requests left starts a stopped book again.
        allowance = profile.premiumSnapshot,
    )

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
        get() = EntryPoints.get(manager.requireActive().component, TranslationEntryPoint::class.java)
}
