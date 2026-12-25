package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.premium.AccountPremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PlayPurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.Unrecorded
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** The Release build knows only the real Google Play and the real backend; the Debug variant adds the fixtures. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PremiumStoreModule {
    @Binds
    abstract fun purchaseStore(store: PlayPurchaseStore): PurchaseStore

    @Binds
    @Unrecorded
    abstract fun premiumBackend(backend: AccountPremiumBackend): PremiumBackend
}
