package com.rubleuskia.foreignlanguagelearner.ui.update

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.rubleuskia.foreignlanguagelearner.network.http.AppUpdateGate
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A screen that needs the backend gives way to the request to update once the backend has refused the version. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class UpdateRequiredScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theScreenGivesWayOnceTheVersionIsRefused() {
        val gate = AppUpdateGate()
        val model = AppUpdateViewModel(gate)
        compose.setContent {
            ForeignLanguageLearnerTheme { ServedVersionOnly(model) { Text("The catalog") } }
        }
        compose.onNodeWithText("The catalog").assertExists()
        compose.onNodeWithTag("update.screen").assertDoesNotExist()
        gate.refuse()
        compose.waitForIdle()
        compose.onNodeWithText("The catalog").assertDoesNotExist()
        compose.onNodeWithTag("update.message").assertTextEquals(
            "This version of the app is no longer supported. Update it to use the catalog, translations and Premium. " +
                "The books on this device stay available.",
        )
    }

    @Test fun theButtonOpensTheStore() {
        var opened = 0
        compose.setContent { ForeignLanguageLearnerTheme { UpdateRequiredContent { opened++ } } }
        compose.onNodeWithTag("update.open-store").performScrollTo().performClick()
        assertEquals(1, opened)
        assertEquals("https://play.google.com/store/apps/details?id=a.b", storeUrl("a.b"))
    }
}
