package com.rubleuskia.foreignlanguagelearner

import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the process needs before its first activity: the stored interface language and an open profile.
 * Lives apart from the Application class so instrumented tests, which run on Hilt's test application, get the
 * same start.
 */
@Singleton
class AppBootstrap @Inject constructor(
    private val deviceSettings: DeviceSettings,
    private val accountModel: AccountModel,
) {
    /** The stored interface language (`interface.language.v1`), the source of truth as on iOS; read fresh every time. */
    fun storedInterfaceLanguage(): String = runBlocking { deviceSettings.interfaceLanguage.first() }

    /** The same setting as it changes: chosen in Settings or brought by a restored backup. */
    val interfaceLanguage: Flow<String> get() = deviceSettings.interfaceLanguage.distinctUntilChanged()

    /** A UI-test launch starts in the fixture's language: stored like a choice in Settings, so a later choice wins. */
    fun storeInterfaceLanguage(tag: String) = runBlocking { deviceSettings.setInterfaceLanguage(tag) }

    /** Opens the stored profile (the signed-in account or the guest) when none is open; opening creates its database. */
    fun ensureProfileOpen() = runBlocking { accountModel.restore() }
}
