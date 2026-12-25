package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.fixtures.FixturePremiumBackend
import com.rubleuskia.foreignlanguagelearner.fixtures.FixturePurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.AccountPremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PlayPurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PurchaseStore
import com.rubleuskia.foreignlanguagelearner.premium.Unrecorded
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** The Debug build: the real store and backend, replaced only while a UI test runs with its launch extras. */
@Module
@InstallIn(SingletonComponent::class)
object PremiumStoreModule {
    @Provides
    @Singleton
    fun purchaseStore(play: PlayPurchaseStore): PurchaseStore = FixturePurchaseStore(play)

    @Provides
    @Singleton
    @Unrecorded
    fun premiumBackend(account: AccountPremiumBackend): PremiumBackend = FixturePremiumBackend(account)
}
