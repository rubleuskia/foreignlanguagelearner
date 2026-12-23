package com.rubleuskia.foreignlanguagelearner.core.context

/** `question_kind` of `POST /v1/sentence-questions` (`docs/PARALLEL_TEXT.md` §4). */
enum class SentenceQuestionKind(val rawValue: String) {
    WHY_THIS_FORM("why_this_form"),
    GRAMMAR("grammar"),
    OTHER_MEANINGS("other_meanings"),
    SIMPLER("simpler"),
    CUSTOM("custom"),
    ;

    /** `why_this_form` and `other_meanings` are about the selected phrase and need one. */
    val needsSelection: Boolean get() = this == WHY_THIS_FORM || this == OTHER_MEANINGS
}

/** A question about one sentence of the book: the sheet "Ask about the sentence" sends it, the gateway answers. */
data class SentenceQuestionRequest(
    val sentence: String,
    /** The selected phrase inside [sentence], or null when the whole sentence is meant. */
    val selectedText: String?,
    val kind: SentenceQuestionKind,
    /** The reader's own question for [SentenceQuestionKind.CUSTOM]; null for the other kinds. */
    val question: String?,
    val sourceLanguage: String,
    val targetLanguage: String,
)

/** `question_quota` of the reply: how many questions the person may still ask today. */
data class QuestionQuota(val limit: Int, val used: Int, val remaining: Int)

data class SentenceQuestionAnswer(val answer: String, val quota: QuestionQuota?)

object SentenceQuestionLimits {
    const val MAXIMUM_SENTENCE_UTF16 = ContextAnalysisLimits.MAXIMUM_SENTENCE_UTF16
    const val MAXIMUM_SELECTION_UTF16 = ContextAnalysisLimits.MAXIMUM_SELECTION_UTF16
    const val MAXIMUM_QUESTION_UTF16 = 300
    const val MAXIMUM_ANSWER_UTF16 = 1_500

    /** The message of a custom question over [MAXIMUM_QUESTION_UTF16]; the UI localizes it by key. */
    const val SHORTEN_QUESTION_MESSAGE = "Shorten the question."
}
