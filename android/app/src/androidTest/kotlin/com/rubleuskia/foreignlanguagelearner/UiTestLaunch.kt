package com.rubleuskia.foreignlanguagelearner

import android.content.Intent
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures

/** The counterpart of the iOS launch arguments: `MainActivity` wiped and seeded through intent extras. */
object UiTestLaunch {
    fun intent(vararg fixtures: String): Intent {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestFixtures.EXTRA_UI_TESTING, true)
            putExtra(UiTestFixtures.EXTRA_FIXTURES, arrayOf(*fixtures))
        }
    }

    fun launch(vararg fixtures: String): ActivityScenario<MainActivity> = ActivityScenario.launch(intent(*fixtures))
}

private const val TIMEOUT_MILLIS = 15_000L

/** Waits for a tagged node, as `waitForExistence` on iOS. */
fun ComposeTestRule.awaitTag(tag: String): SemanticsNodeInteraction {
    waitUntil(TIMEOUT_MILLIS) { onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    return onNodeWithTag(tag, useUnmergedTree = true)
}

/** Waits up to [timeoutMillis] for a tagged node and reports whether it came, as `waitForExistence` returning false. */
fun ComposeTestRule.awaitTagOrNull(tag: String, timeoutMillis: Long): Boolean = try {
    waitUntil(timeoutMillis) { onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    true
} catch (_: ComposeTimeoutException) {
    false
}

fun ComposeTestRule.awaitText(text: String, substring: Boolean = false): SemanticsNodeInteraction {
    waitUntil(TIMEOUT_MILLIS) { onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty() }
    return onAllNodes(hasText(text, substring = substring)).onFirst()
}

fun ComposeTestRule.assertNoTag(tag: String) {
    assert(onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()) { "Unexpected node $tag" }
}

/** Taps a word of the page's first line: the centre of the page may be the blank line between two paragraphs. */
internal fun ComposeTestRule.tapFirstLineOfTheText() {
    onAllNodes(hasTestTag("reader.transcript"), useUnmergedTree = true)[0]
        .performTouchInput { click(percentOffset(FIRST_LINE_X, FIRST_LINE_Y)) }
}

private const val FIRST_LINE_X = 0.15f
private const val FIRST_LINE_Y = 0.05f
