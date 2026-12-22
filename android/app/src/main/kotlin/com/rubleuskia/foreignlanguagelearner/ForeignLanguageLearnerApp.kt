package com.rubleuskia.foreignlanguagelearner

import android.app.Application
import android.os.Build
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

@HiltAndroidApp
class ForeignLanguageLearnerApp : Application() {
    @Inject
    lateinit var deviceSettings: DeviceSettings

    @Inject
    lateinit var profileScopeManager: ProfileScopeManager

    /** The stored interface language (`interface.language.v1`), the source of truth as on iOS; read fresh every time. */
    fun storedInterfaceLanguage(): String = runBlocking { deviceSettings.interfaceLanguage.first() }

    override fun onCreate() {
        super.onCreate()
        // Before API 33 AppCompat applies the requested locales to every activity created afterwards, so the small
        // DataStore file is read synchronously here. On API 33+ the framework needs an activity: see MainActivity.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) InterfaceLocale.apply(storedInterfaceLanguage())
        // Until accounts arrive (phase 8) the guest is the only profile; opening it creates its database.
        profileScopeManager.open(AccountProfile.guest)
    }
}
