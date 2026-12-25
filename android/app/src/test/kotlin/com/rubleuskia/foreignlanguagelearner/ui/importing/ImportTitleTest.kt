package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The titles of the import pages at the largest font: the second line used to be cut by the fixed height of the bar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ru-rRU-w411dp-h891dp-xxhdpi")
class ImportTitleTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val closing = object : ExternalResource() {
        override fun after() = profiles.close()
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var profiles: ProfileScopeManager
    private val gate = PersonalBookGate(FakePremiumBackend().apply { premium = true })

    @Before
    fun setUp() {
        profiles = MemoryProfile(folder.root).open()
        RuntimeEnvironment.setFontScale(2f)
        compose.activityRule.scenario.recreate()
    }

    private fun assertWhole(title: Int) {
        val text = compose.activity.getString(title)
        val node = compose.onNodeWithText(text).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts)
        val layout = layouts.single()
        assertEquals("the font follows the setting", 2f, layout.layoutInput.density.fontScale)
        assertFalse("$text overflows", layout.hasVisualOverflow)
        assertEquals("$text is cut", layout.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private fun theWizardShowsWholeTitles() {
        val wizard = ImportWizardViewModel(SavedStateHandle(), ProfileServices(profiles), gate)
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                ImportWizardScreen(rememberNavController(), wizard) { _, _ -> }
            }
        }
        assertWhole(R.string.step_1_of_2_choose_files)

        val book = folder.newFile("Lalka.txt").apply { writeText("Ala ma kota.") }
        wizard.pickText(compose.activity.contentResolver, Uri.fromFile(book))
        compose.onNodeWithTag("import.check").performScrollTo().performClick()
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodes(hasTestTag("import.commit")).fetchSemanticsNodes().isNotEmpty()
        }
        assertWhole(R.string.step_2_of_2_review_book)
    }

    @Test
    fun theRussianStepsAreWhole() = theWizardShowsWholeTitles()

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h640dp-xhdpi")
    fun theRussianStepsAreWholeOnANarrowPhone() = theWizardShowsWholeTitles()

    @Test
    @Config(qualifiers = "pl-rPL-w360dp-h740dp-xxhdpi")
    fun thePolishStepsAreWhole() = theWizardShowsWholeTitles()

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xxhdpi")
    fun theEnglishStepsAreWhole() = theWizardShowsWholeTitles()

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h640dp-xhdpi")
    fun theTitleOfTheRecordingIsWhole() {
        val importer = LegacyImportViewModel(ProfileServices(profiles), gate)
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                LegacyImportScreen(rememberNavController(), importer)
            }
        }
        assertWhole(R.string.add_material)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
