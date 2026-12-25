package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.profile.GuestTransfer
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.network.translation.CloudAnalysisAvailability
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountGateway
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import com.rubleuskia.foreignlanguagelearner.ui.account.CatalogActivity
import com.rubleuskia.foreignlanguagelearner.ui.account.CognitoAccountGateway
import com.rubleuskia.foreignlanguagelearner.ui.account.HiltProfileScopes
import com.rubleuskia.foreignlanguagelearner.ui.account.ProfileScopes
import com.rubleuskia.foreignlanguagelearner.ui.account.ProfileScreens
import com.rubleuskia.foreignlanguagelearner.ui.account.ShownProfileScreens
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Singleton

/**
 * Whether a Google account is open, as the translation gateways and the reader's "Explain" button read it: the
 * active profile is not the guest. A cloud session that ended surfaces later as `unauthorized` from the client.
 */
fun interface AccountPresence {
    fun isSignedIn(): Boolean
}

/** The account model and the two seams the network module leaves to the app (`AccountNetworkModule`). */
@Module
@InstallIn(SingletonComponent::class)
object AccountModule {
    @Provides
    @Singleton
    fun accountPresence(profiles: ProfileScopeManager): AccountPresence =
        AccountPresence { profiles.active.value?.profile?.isGuest == false }

    /**
     * A book on its way into the active profile from the catalog or the built-in library, or files on their way from it
     * to the synchronization; no profile, no work.
     */
    @Provides
    @Singleton
    fun catalogActivity(profiles: ProfileScopeManager): CatalogActivity = CatalogActivity {
        profiles.active.value
            ?.let { EntryPoints.get(it.component, CatalogEntryPoint::class.java) }
            ?.let { it.catalog().busy || it.builtinDownloads().busy || it.cloudAlignment().busy }
            ?: false
    }

    @Provides
    @Singleton
    @Suppress("LongParameterList")
    fun accountModel(
        gateway: AccountGateway,
        profiles: ProfileScopes,
        screens: ProfileScreens,
        transfer: GuestTransfer,
        storage: ProfileStorage,
        settings: DeviceSettings,
        catalog: CatalogActivity,
    ): AccountModel = AccountModel(
        gateway,
        profiles,
        screens,
        transfer,
        storage,
        settings,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        catalog = catalog,
    )

    /**
     * "Enable cloud analysis" as the translation services read it: the active profile's value, kept in step with the DataStore,
     * so the non-suspending check never blocks a request.
     */
    @Provides
    @Singleton
    fun cloudAnalysisAvailability(settings: DeviceSettings): CloudAnalysisAvailability {
        val enabled = settings.isCloudAnalysisEnabled
            .stateIn(CoroutineScope(SupervisorJob() + Dispatchers.IO), SharingStarted.Eagerly, false)
        return CloudAnalysisAvailability { enabled.value }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AccountBindings {
    @Binds
    abstract fun accountGateway(gateway: CognitoAccountGateway): AccountGateway

    @Binds
    abstract fun profileScopes(scopes: HiltProfileScopes): ProfileScopes

    @Binds
    abstract fun profileScreens(screens: ShownProfileScreens): ProfileScreens
}
