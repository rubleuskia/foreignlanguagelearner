package com.rubleuskia.foreignlanguagelearner.core.context

/**
 * The sentences of one page of a book, translated together by `POST /v1/page-translations` (`docs/PARALLEL_TEXT.md`
 * §6): consecutive, in reading order, one translation for each in the answer.
 */
data class PageTranslationRequest(
    val sentences: List<String>,
    val sourceLanguage: String,
    val targetLanguage: String,
)

/** What one page request may carry; a longer page goes in several requests. */
object PageTranslationLimits {
    const val MAXIMUM_SENTENCES = 24

    /** UTF-16 units of all the sentences of a request together. */
    const val MAXIMUM_TEXT_UTF16 = 2_000

    /** A longer sentence cannot go into a page request at all. */
    const val MAXIMUM_SENTENCE_UTF16 = ContextAnalysisLimits.MAXIMUM_SENTENCE_UTF16

    /** Whether [sentence] may be one of the sentences of a page request. */
    fun accepts(sentence: String): Boolean = sentence.isNotBlank() && sentence.length <= MAXIMUM_SENTENCE_UTF16

    /** Whether [sentences] fit one request. */
    fun fit(sentences: List<String>): Boolean =
        sentences.size in 1..MAXIMUM_SENTENCES && sentences.all(::accepts) &&
            sentences.sumOf { it.length } <= MAXIMUM_TEXT_UTF16
}
