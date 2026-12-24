package com.rubleuskia.foreignlanguagelearner.data.di

import android.content.Context
import androidx.core.app.LocaleManagerCompat
import com.rubleuskia.foreignlanguagelearner.data.profile.GuestTransfer
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.secrets.SessionSecrets
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceDataStore
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides
    @Singleton
    fun profileStorage(@ApplicationContext context: Context): ProfileStorage =
        ProfileStorage(ProfileStorage.Roots(files = context.filesDir, caches = context.cacheDir))

    /** The store is process-wide ([DeviceDataStore]); the component only wraps it. */
    @Provides
    @Singleton
    fun deviceSettings(@ApplicationContext context: Context): DeviceSettings =
        DeviceSettings(DeviceDataStore.of(context)) {
            // Not the locales of the app: those are the interface language already applied.
            val locales = LocaleManagerCompat.getSystemLocales(context)
            (0 until locales.size()).mapNotNull { locales[it]?.toLanguageTag() }
        }

    @Provides
    @Singleton
    fun sessionSecrets(@ApplicationContext context: Context): SessionSecrets = SessionSecrets(context)

    @Provides
    @Singleton
    fun guestTransfer(
        storage: ProfileStorage,
        settings: DeviceSettings,
    ): GuestTransfer = GuestTransfer(storage, settings)
}
