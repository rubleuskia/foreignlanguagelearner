package com.rubleuskia.foreignlanguagelearner

import android.app.Application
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

    override fun onCreate() {
        super.onCreate()
        // The stored interface language (`interface.language.v1`) is the source of truth, as on iOS; it must be
        // applied before the first activity is created, so the small DataStore file is read synchronously here.
        val language = runBlocking { deviceSettings.interfaceLanguage.first() }
        InterfaceLocale.apply(language)
    }
}
