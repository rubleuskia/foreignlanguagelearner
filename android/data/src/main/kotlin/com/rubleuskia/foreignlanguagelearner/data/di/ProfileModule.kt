package com.rubleuskia.foreignlanguagelearner.data.di

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope

@Module
@InstallIn(ProfileComponent::class)
object ProfileModule {
    @Provides
    @ProfileScoped
    fun database(
        @ApplicationContext context: Context,
        storage: ProfileStorage,
        profile: AccountProfile,
    ): ProfileDatabase =
        ProfileDatabase.open(context, storage.file(ProfileStorage.Item.STORE, profile.id))

    @Provides
    @ProfileScoped
    fun settings(storage: ProfileStorage, profile: AccountProfile, scope: CoroutineScope): ProfileSettings =
        ProfileSettings(
            PreferenceDataStoreFactory.create(scope = scope) { storage.file(ProfileStorage.Item.DEFAULTS, profile.id) },
        )
}
