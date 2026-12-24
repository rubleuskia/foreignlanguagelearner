package com.rubleuskia.foreignlanguagelearner.ui.common

import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** R3-AND1-03: the keyboard replaced Polish titles with words of the phone's language. */
@RunWith(RobolectricTestRunner::class)
class SearchFieldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theKeyboardIsAskedNotToCorrectTheQuery() {
        compose.setContent { SearchField("", {}, R.string.search_library, Modifier.testTag("search")) }
        compose.onNodeWithTag("search").performClick()
        compose.waitForIdle()
        val info = EditorInfo()
        compose.runOnUiThread {
            val editor = compose.activity.window.decorView.descendants().first { it.onCheckIsTextEditor() }
            checkNotNull(editor.onCreateInputConnection(info))
        }
        assertTrue("a text field", info.inputType and InputType.TYPE_CLASS_TEXT != 0)
        assertEquals(0, info.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        // Gboard replaces words unless this flag is set too.
        assertTrue("no suggestions", info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }
}
