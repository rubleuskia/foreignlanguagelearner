package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** R2-AND2-12: typing faster than the view model answers must not reorder, drop or repeat letters. */
@RunWith(RobolectricTestRunner::class)
class FieldTextTest {
    @get:Rule val compose = createComposeRule()

    /** What the view model shows, and the edits it has not answered yet. */
    private var shown by mutableStateOf("")
    private val edits = mutableListOf<String>()

    @Before
    fun setUp() = compose.setContent {
        val field = rememberFieldText(shown) { edits += it }
        OutlinedTextField(field.text, field::edit, Modifier.testTag("field"))
    }

    private fun type(text: String) = text.forEach { compose.onNodeWithTag("field").performTextInput(it.toString()) }

    @Test
    fun lettersTypedBeforeTheAnswerStayInOrder() {
        type("wie")
        assertEquals(listOf("w", "wi", "wie"), edits)
        shown = "w"
        compose.waitForIdle()
        type("d")
        shown = "wie"
        compose.waitForIdle()
        type("z")
        shown = "wiedz"
        compose.waitForIdle()
        compose.onNodeWithTag("field").assertTextEquals("wiedz")
        assertEquals("wiedz", edits.last())
    }

    @Test
    fun aValueSetByTheViewModelReplacesTheText() {
        type("ab")
        shown = "ab"
        compose.waitForIdle()
        shown = ""
        compose.waitForIdle()
        compose.onNodeWithTag("field").assertTextEquals("")
        type("c")
        assertEquals("c", edits.last())
    }
}
