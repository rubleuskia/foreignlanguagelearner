package com.rubleuskia.foreignlanguagelearner

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.rubleuskia.foreignlanguagelearner.ui.AppShell
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import dagger.hilt.android.AndroidEntryPoint

/** AppCompatActivity, not ComponentActivity: per-app locales on API 26–32 are applied by AppCompat. */
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            ForeignLanguageLearnerTheme {
                AppShell()
            }
        }
    }
}
