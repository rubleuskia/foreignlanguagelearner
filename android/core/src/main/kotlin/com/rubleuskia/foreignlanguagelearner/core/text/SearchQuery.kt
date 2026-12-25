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
        /**
         * Letters with no decomposition stay after the marks are gone, so they are named here: "ł" is not an "l" with a
         * mark, and iOS takes "ß" for "ss" and the final "ς" for "σ" as the same letter in another case.
         */
        fun fold(text: String): String {
            val decomposed = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
            return buildString(decomposed.length) {
                for (char in decomposed) {
                    when {
                        char == 'ł' -> append('l')
                        char == 'ß' -> append("ss")
                        char == 'ς' -> append('σ')
                        char.category != CharCategory.NON_SPACING_MARK -> append(char)
                    }
                }
            }
        }
    }
}
