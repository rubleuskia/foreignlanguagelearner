package com.rubleuskia.foreignlanguagelearner.core.text

import java.text.Normalizer
import java.util.Locale

/**
 * What was typed into a search field: the one rule for the library, the catalog and the dictionary.
 *
 * Case, diacritics and spaces around the query do not matter, so a learner finds "Łąka o świcie" without a Polish
 * keyboard. Mirrors `SearchQuery` on iOS.
 */
class SearchQuery(text: String) {
    private val folded = fold(SwiftText.trimWhitespaceAndNewlines(text))

    /** Nothing to search for: every text matches. */
    val isEmpty: Boolean get() = folded.isEmpty()

    fun matches(text: String): Boolean = isEmpty || fold(text).contains(folded)

    private companion object {
        /** "ł" is a letter of its own in Unicode, not an "l" with a mark, so removing the marks leaves it. */
        fun fold(text: String): String {
            val decomposed = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
            return buildString(decomposed.length) {
                for (char in decomposed) {
                    if (char == 'ł') append('l') else if (char.category != CharCategory.NON_SPACING_MARK) append(char)
                }
            }
        }
    }
}
