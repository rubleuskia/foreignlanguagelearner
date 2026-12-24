package com.rubleuskia.foreignlanguagelearner

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.CatalogPoller
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.library.LibraryStartup
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import com.rubleuskia.foreignlanguagelearner.ui.AppShell
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import com.rubleuskia.foreignlanguagelearner.ui.youtube.YouTubeIncomingLinks
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/** AppCompatActivity, not ComponentActivity: per-app locales on API 26–32 are applied by AppCompat. */
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    @Inject
    lateinit var bootstrap: AppBootstrap

    @Inject
    lateinit var profileScopeManager: ProfileScopeManager

    @Inject
    lateinit var libraryStartup: LibraryStartup

    @Inject
    lateinit var youtubeLinks: YouTubeIncomingLinks

    /** Catalog polling follows the process lifecycle from the first launch, as `CatalogService` on iOS. */
    @Inject
    lateinit var catalogPoller: CatalogPoller

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // On API 33+ the per-app locale lives in the framework and can be set only once an activity exists; when
        // the stored language differs (first launch), the framework recreates this activity with it. The value is
        // read fresh because a language change in Settings also recreates the activity.
        bootstrap.ensureProfileOpen()
        // A UI test starts in its fixture's language; a recreated activity keeps what the test chose in Settings.
        if (savedInstanceState == null && UiTestFixtures.requested(intent)) {
            bootstrap.storeInterfaceLanguage(UiTestFixtures.interfaceLanguage(intent))
        }
        InterfaceLocale.apply(bootstrap.storedInterfaceLanguage())
        // A recreated activity (locale change, rotation) keeps the data the test already acted on: seed on a fresh launch only.
        if (savedInstanceState == null) seedFixtures()
        libraryStartup.start()
        catalogPoller.ensureStarted()
        // A YouTube link shared to the app or opened with it goes to the import screen (the share-intent path).
        if (savedInstanceState == null) youtubeLinks.accept(intent)
        setContent {
            ForeignLanguageLearnerTheme {
                AppShell()
            }
        }
    }

    /** `singleTask`: a link shared while the app runs arrives here instead of a new activity. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        youtubeLinks.accept(intent)
    }

    /** UI tests replace the guest's data before the first frame; the wait is a few milliseconds on an empty profile. */
    private fun seedFixtures() {
        if (!UiTestFixtures.requested(intent)) return
        val entry = profileScopeManager.active.value?.entry ?: return
        runBlocking { UiTestFixtures.apply(intent, entry) }
        libraryStartup.restart()
    }
}
