package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService
import com.rubleuskia.foreignlanguagelearner.ui.assertNoBrokenWords
import com.rubleuskia.foreignlanguagelearner.ui.common.BundledCovers
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The names of the covers at the largest font: they used to break inside a word ("Книж/ная полка"). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BookCoverPickerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun assertNamesKeepTheirWords() {
        RuntimeEnvironment.setFontScale(2f)
        compose.activityRule.scenario.recreate()
        assertEquals(2f, compose.activity.resources.configuration.fontScale)
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                Column { BookCoverPicker(CoverChoice.Custom(ByteArray(0)), onSelect = {}, onPickCustom = {}) }
            }
        }
        val names = BookCoverService.bundled.map(BundledCovers::label) + R.string.uploaded_cover
        for (name in names) compose.onNodeWithText(compose.activity.getString(name)).assertExists()
        compose.assertNoBrokenWords()
    }

    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-xxhdpi")
    fun theRussianNamesKeepTheirWords() = assertNamesKeepTheirWords()

    @Test
    @Config(qualifiers = "pl-rPL-w360dp-h740dp-xxhdpi")
    fun thePolishNamesKeepTheirWords() = assertNamesKeepTheirWords()
}
