package com.rubleuskia.foreignlanguagelearner.di

import android.content.Context
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.premium.CatalogBookGate
import com.rubleuskia.foreignlanguagelearner.premium.KnownPremium
import com.rubleuskia.foreignlanguagelearner.premium.PlayPurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PremiumModel
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.RecordingPremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.StoredPremium
import com.rubleuskia.foreignlanguagelearner.premium.Unrecorded
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

/**
 * Premium for the process. `PremiumStoreModule` of the build type binds the store and the backend; every answer of that
 * backend about Premium is kept for the open profile on its way to the app.
 */
@Module
@InstallIn(SingletonComponent::class)
object PremiumModule {
    @Provides
    @Singleton
    fun playPurchaseStore(@ApplicationContext context: Context): PlayPurchaseStore = PlayPurchaseStore(context)

    @Provides
    @Singleton
    fun premiumBackend(@Unrecorded backend: PremiumBackend, profiles: ProfileScopeManager): PremiumBackend =
        RecordingPremiumBackend(backend, profiles)

    @Provides
    @Singleton
    fun catalogBookGate(backend: PremiumBackend, profiles: ProfileScopeManager): CatalogBookGate =
        CatalogBookGate(backend, profiles)

    @Provides
    @Singleton
    fun knownPremium(profiles: ProfileScopeManager): KnownPremium = StoredPremium(profiles)

    @Provides
    @Singleton
    fun premiumModel(store: PurchaseStore, backend: PremiumBackend): PremiumModel =
        PremiumModel(store, backend, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
}
