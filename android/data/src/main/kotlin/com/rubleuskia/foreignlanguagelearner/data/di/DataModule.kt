package com.rubleuskia.foreignlanguagelearner.data.di

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.data.profile.GuestTransfer
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.secrets.SessionSecrets
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides
    @Singleton
    fun profileStorage(@ApplicationContext context: Context): ProfileStorage =
        ProfileStorage(ProfileStorage.Roots(files = context.filesDir, caches = context.cacheDir))

    @Provides
    @Singleton
    fun deviceSettings(@ApplicationContext context: Context): DeviceSettings =
        DeviceSettings(PreferenceDataStoreFactory.create { File(context.filesDir, DeviceSettings.FILE_NAME) })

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
