package com.rubleuskia.foreignlanguagelearner

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.CatalogPoller
import com.rubleuskia.foreignlanguagelearner.fixtures.LiveTestSession
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.library.LibraryStartup
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import com.rubleuskia.foreignlanguagelearner.ui.AppShell
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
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

    /** Catalog polling follows the process lifecycle from the first launch, as `CatalogService` on iOS. */
    @Inject
    lateinit var catalogPoller: CatalogPoller

    @Inject
    lateinit var liveTestSession: LiveTestSession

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
        lifecycleScope.launch { bootstrap.interfaceLanguage.collect(InterfaceLocale::apply) }
        // A recreated activity (locale change, rotation) keeps the data the test already acted on: seed on a fresh launch only.
        if (savedInstanceState == null) {
            seedFixtures()
            lifecycleScope.launch { liveTestSession.open(intent) }
        }
        libraryStartup.start()
        catalogPoller.ensureStarted()
        setContent {
            ForeignLanguageLearnerTheme {
                AppShell()
            }
        }
    }

    /** UI tests replace the guest's data before the first frame; the wait is a few milliseconds on an empty profile. */
    private fun seedFixtures() {
        if (!UiTestFixtures.requested(intent)) return
        val entry = profileScopeManager.active.value?.entry ?: return
        runBlocking { UiTestFixtures.apply(intent, entry) }
        libraryStartup.restart()
    }
}
