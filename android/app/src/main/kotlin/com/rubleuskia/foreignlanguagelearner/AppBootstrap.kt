package com.rubleuskia.foreignlanguagelearner

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the process needs before its first activity: the stored interface language and an open guest profile.
 * Lives apart from the Application class so instrumented tests, which run on Hilt's test application, get the
 * same start.
 */
@Singleton
class AppBootstrap @Inject constructor(
    private val deviceSettings: DeviceSettings,
    private val profileScopeManager: ProfileScopeManager,
) {
    /** The stored interface language (`interface.language.v1`), the source of truth as on iOS; read fresh every time. */
    fun storedInterfaceLanguage(): String = runBlocking { deviceSettings.interfaceLanguage.first() }

    /** Until accounts arrive (phase 8) the guest is the only profile; opening it creates its database. */
    fun ensureProfileOpen() {
        if (profileScopeManager.active.value == null) profileScopeManager.open(AccountProfile.guest)
    }
}
