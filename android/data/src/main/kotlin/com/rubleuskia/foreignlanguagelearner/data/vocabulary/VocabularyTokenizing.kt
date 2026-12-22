package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import com.rubleuskia.foreignlanguagelearner.data.model.SourceLanguage
import java.text.Normalizer
import java.util.Locale

sealed class ReadingVocabularyException(message: String) : Exception(message) {
    class InvalidLanguage : ReadingVocabularyException("Enter a valid source language tag.")
    class NotReady : ReadingVocabularyException("Reading vocabulary is still updating. Retry when it is ready.")
    class Changed : ReadingVocabularyException("The text or known words changed. Review the completion again.")
    class MissingItem : ReadingVocabularyException("This book or chapter is no longer available.")
}

/** Word forms of a text for the reading vocabulary; the rules of `VocabularyTokenizer` on iOS. */
interface VocabularyTokenizing {
    val version: Int
    fun language(input: String): String
    fun groupLanguage(input: String): String = SourceLanguage.canonical(language(input))
    fun normalized(text: String): String
    fun forms(text: String): Set<String>
}

// TODO(phase1): replace with the core tokenizer; the regex and normalization copy VocabularyTokenizer.swift.
object BasicVocabularyTokenizer : VocabularyTokenizing {
    override val version: Int = 1
    private const val MAX_TAG_LENGTH = 64
    private val word = Regex("\\p{L}[\\p{L}\\p{M}]*(?:['’]\\p{L}[\\p{L}\\p{M}]*)*")
    private val tag = Regex("^[a-z]{2,8}(?:-[a-z0-9]{1,8})*$")

    override fun language(input: String): String {
        val value = input.trim().replace('_', '-').lowercase(Locale.ROOT)
        if (value.length > MAX_TAG_LENGTH || !tag.matches(value)) throw ReadingVocabularyException.InvalidLanguage()
        return value
    }

    override fun normalized(text: String): String =
        Normalizer.normalize(
            Normalizer.normalize(text, Normalizer.Form.NFC).replace('’', '\'').lowercase(Locale.ROOT),
            Normalizer.Form.NFC,
        )

    override fun forms(text: String): Set<String> = word.findAll(text).mapTo(LinkedHashSet()) { normalized(it.value) }
}
