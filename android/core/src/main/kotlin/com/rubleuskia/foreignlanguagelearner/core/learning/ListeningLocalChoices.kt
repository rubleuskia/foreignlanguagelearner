package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import kotlin.random.Random

/** Offline distractors for listening practice: other translations, never the answer or a repeat. */
object ListeningLocalChoices {
    const val COUNT = 3

    fun distractors(answer: String, translations: List<String>, random: Random = Random.Default): List<String> {
        fun key(value: String): String =
            SwiftText.splitOnWhitespace(SwiftText.foldCaseAndDiacritics(value)).joinToString(" ")
        val seen = hashSetOf(key(answer))
        val result = ArrayList<String>()
        for (value in translations.shuffled(random)) {
            val trimmed = SwiftText.trimWhitespaceAndNewlines(value)
            if (trimmed.isEmpty() || !seen.add(key(trimmed))) continue
            result.add(trimmed)
            if (result.size == COUNT) break
        }
        return result
    }
}
