package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.net.Uri
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.premium.premiumGate
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** R4-IOS1-01: "Add material" is longer than a small phone, and what went wrong has to be on the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w320dp-h480dp")
class LegacyImportScreenTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val closing = object : ExternalResource() {
        override fun after() = profiles.close()
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var profiles: ProfileScopeManager
    private lateinit var viewModel: LegacyImportViewModel

    @Before
    fun setUp() {
        profiles = MemoryProfile(folder.root).open()
        viewModel = LegacyImportViewModel(
            ProfileServices(profiles),
            premiumGate(),
        )
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                LegacyImportScreen(rememberNavController(), viewModel)
            }
        }
    }

    private val accessibility get() = compose.activity.getSystemService(AccessibilityManager::class.java)

    private fun file(name: String, bytes: ByteArray): File = folder.newFile(name).apply { writeBytes(bytes) }

    private fun pickTranscript(file: File) =
        viewModel.pickTranscript(compose.activity.contentResolver, Uri.fromFile(file))

    @Test
    fun aTranscriptThatCannotBeReadShowsWhyOnTheScreen() {
        compose.onNodeWithTag("import.transcript").assertIsDisplayed()
        repeat(2) { attempt ->
            pickTranscript(file("broken$attempt.txt", byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte())))
            compose.waitUntil(TIMEOUT_MILLIS) {
                compose.waitForIdle()
                viewModel.state.value.vocabularyError != null
            }
            val message = Localize.message(compose.activity, checkNotNull(viewModel.state.value.vocabularyError))
            // The state changes on a background thread, before the screen draws the message and scrolls to it.
            compose.waitUntil(TIMEOUT_MILLIS) { compose.onNodeWithText(message).isDisplayed() }
            // The next file is chosen at the top again.
            compose.onNodeWithTag("import.media").performScrollTo()
        }
    }

    /** LIVE-11: the switch stood apart from its label, which did nothing when tapped and was not read with it. */
    @Test
    fun theLabelOfThePartsBelongsToItsSwitch() {
        val row = compose.onNodeWithTag("import.split")
        row.performScrollTo().assertIsOff().assertTextEquals("Split into parts")
        compose.onNodeWithText("Split into parts", useUnmergedTree = true).performTouchInput { click() }
        row.assertIsOn()
        assertTrue(viewModel.state.value.split)
    }

    @Test
    fun aFailedImportShowsWhyOnTheScreen() {
        shadowOf(accessibility).setEnabled(true)
        viewModel.pickMedia(compose.activity.contentResolver, Uri.fromFile(file("voice.mp3", ByteArray(8))))
        val transcript = file("text.txt", "Ala ma kota.".toByteArray())
        pickTranscript(transcript)
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodes(hasTestTag("import.commit") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        // The file is no longer the reviewed one, so the import refuses it.
        transcript.writeText("Kot ma Alę.")
        compose.onNodeWithTag("import.commit").performScrollTo().performClick()
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodes(hasTestTag("import.error")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("import.error").assertIsDisplayed()
        val message = Localize.message(compose.activity, checkNotNull(viewModel.state.value.error))
        val announced = shadowOf(accessibility).sentAccessibilityEvents
            .filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }.flatMap { it.text }
        assertEquals("TalkBack reads the error once", listOf(message), announced.map { it.toString() })
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
