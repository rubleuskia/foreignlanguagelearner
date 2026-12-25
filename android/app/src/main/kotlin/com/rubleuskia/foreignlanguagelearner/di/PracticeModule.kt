package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ListeningChoices
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScoped
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.learning.LearningSessionStore
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningChoicesGateway
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningRequest
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningSessionStore
import com.rubleuskia.foreignlanguagelearner.data.learning.PracticeSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.network.translation.AccountTranslationClient
import com.rubleuskia.foreignlanguagelearner.network.translation.CloudAnalysisAvailability
import com.rubleuskia.foreignlanguagelearner.network.translation.ListeningInput
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The listening choices of the account backend (`AccountTranslationClient.listeningChoices` on iOS), gated like the
 * dictionary's cloud gateways: cloud analysis switched off is `missingConfiguration`, a guest with cloud analysis
 * on is `unauthorized` before any request goes out; everything else, a cloud session that ended included, comes
 * back from the client as a `ContextAnalysisException`, and the listening round falls back to the offline distractors.
 */
class AccountListeningChoicesGateway(
    private val delegate: suspend (ListeningInput) -> ListeningChoices,
    private val availability: CloudAnalysisAvailability,
    private val presence: AccountPresence,
) : ListeningChoicesGateway {
    override suspend fun choices(request: ListeningRequest): ListeningChoices {
        if (!availability.isEnabled()) throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
        if (!presence.isSignedIn()) throw ContextAnalysisException(ContextAnalysisError.UNAUTHORIZED)
        return delegate(
            ListeningInput(
                phrase = request.phrase,
                dictionaryTranslation = request.dictionaryTranslation,
                sourceLanguage = request.sourceLanguage,
                targetLanguage = request.targetLanguage,
            ),
        )
    }
}

/** The listening-choices gateway outlives a profile: the `network` account client behind the account gate. */
@Module
@InstallIn(SingletonComponent::class)
object PracticeModule {
    @Provides
    @Singleton
    fun listeningChoicesGateway(
        client: AccountTranslationClient,
        availability: CloudAnalysisAvailability,
        presence: AccountPresence,
    ): ListeningChoicesGateway = AccountListeningChoicesGateway(client::listeningChoices, availability, presence)
}

/** The practice stores of one profile: the round, listening practice and the cooldown settings. */
@Module
@InstallIn(ProfileComponent::class)
object ProfilePracticeModule {
    @Provides
    @ProfileScoped
    fun learningSessions(
        database: ProfileDatabase,
        dictionary: DictionaryStore,
        settings: ProfileSettings,
        history: ActivityHistoryRepository,
    ): LearningSessionStore = LearningSessionStore(database, dictionary, settings, history)

    @Provides
    @ProfileScoped
    fun listeningSessions(
        database: ProfileDatabase,
        settings: ProfileSettings,
        environment: PhraseAudioEnvironment,
        gateway: ListeningChoicesGateway,
        device: DeviceSettings,
    ): ListeningSessionStore =
        ListeningSessionStore(database, settings, environment, gateway, { device.isCloudAnalysisEnabled.first() })

    @Provides
    @ProfileScoped
    fun practiceSettings(settings: ProfileSettings): PracticeSettings = PracticeSettings(settings)
}

/** The profile-scoped practice objects reachable from the active [ProfileComponent]. */
@EntryPoint
@InstallIn(ProfileComponent::class)
interface PracticeEntryPoint {
    fun settings(): ProfileSettings

    fun dictionaryStore(): DictionaryStore

    fun learningSessions(): LearningSessionStore

    fun listeningSessions(): ListeningSessionStore

    fun practiceSettings(): PracticeSettings

    fun phraseAudioEnvironment(): PhraseAudioEnvironment

    fun contextualTranslation(): ContextualTranslationCoordinator

    fun wordExplanations(): WordExplanationGateway
}

/** What the practice screens need from the active profile; tests substitute it. */
interface PracticeServices {
    val entry: PracticeEntryPoint
}

@Singleton
class ProfilePracticeServices @Inject constructor(private val manager: ProfileScopeManager) : PracticeServices {
    override val entry: PracticeEntryPoint
        get() = EntryPoints.get(
            manager.requireActive().component,
            PracticeEntryPoint::class.java,
        )
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PracticeServicesModule {
    @Binds
    abstract fun services(implementation: ProfilePracticeServices): PracticeServices
}
