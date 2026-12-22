package com.rubleuskia.foreignlanguagelearner

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import com.rubleuskia.foreignlanguagelearner.ui.AppShell
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import dagger.hilt.android.AndroidEntryPoint

/** AppCompatActivity, not ComponentActivity: per-app locales on API 26–32 are applied by AppCompat. */
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // On API 33+ the per-app locale lives in the framework and can be set only once an activity exists; when
        // the stored language differs (first launch), the framework recreates this activity with it. The value is
        // read fresh because a language change in Settings also recreates the activity.
        InterfaceLocale.apply((application as ForeignLanguageLearnerApp).storedInterfaceLanguage())
        setContent {
            ForeignLanguageLearnerTheme {
                AppShell()
            }
        }
    }
}
