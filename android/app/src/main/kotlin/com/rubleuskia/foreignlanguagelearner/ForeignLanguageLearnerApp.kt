package com.rubleuskia.foreignlanguagelearner

import android.app.Application
import android.os.Build
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ForeignLanguageLearnerApp : Application() {
    @Inject
    lateinit var bootstrap: AppBootstrap

    @Inject
    lateinit var downloads: BookDownloadService

    override fun onCreate() {
        super.onCreate()
        downloads.removeAbandonedDownloads()
        // Before API 33 AppCompat applies the requested locales to every activity created afterwards, so the small
        // DataStore file is read synchronously here. On API 33+ the framework needs an activity: see MainActivity.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            InterfaceLocale.apply(
                bootstrap.storedInterfaceLanguage(),
            )
        }
        bootstrap.ensureProfileOpen()
    }
}
