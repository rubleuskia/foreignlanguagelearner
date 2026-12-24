package com.rubleuskia.foreignlanguagelearner.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals

/** No text on the screen ends a line inside a word, as "Неверн/о" did with a large font. */
fun ComposeTestRule.assertNoBrokenWords() {
    val texts = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .mapNotNull { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            results.firstOrNull()
        }
    check(texts.isNotEmpty()) { "No text on the screen" }
    assertEquals(emptyList<String>(), texts.mapNotNull(::brokenLine))
}

private fun brokenLine(layout: TextLayoutResult): String? {
    val text = layout.layoutInput.text.text
    val line = (0 until layout.lineCount - 1).firstOrNull {
        val end = layout.getLineEnd(it)
        end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
    } ?: return null
    return "$text / ${text.substring(layout.getLineEnd(line))}"
}
