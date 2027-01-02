package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The context analysis failure codes; `userMessage` carries the iOS English text, which the UI localises by code. */
@Serializable
enum class ContextAnalysisError(val rawValue: String, val userMessage: String) {
    @SerialName("invalidContext")
    INVALID_CONTEXT("invalidContext", "The saved source context is missing or no longer matches this phrase."),

    @SerialName("invalidLanguage")
    INVALID_LANGUAGE("invalidLanguage", "The source or target language code is invalid."),

    @SerialName("inputTooLarge")
    INPUT_TOO_LARGE("inputTooLarge", "Select a shorter phrase or use less surrounding context."),

    @SerialName("missingConfiguration")
    MISSING_CONFIGURATION("missingConfiguration", "Contextual translation is not configured."),

    @SerialName("unauthorized")
    UNAUTHORIZED("unauthorized", "Sign in to your account in Settings to use contextual translation."),

    @SerialName("forbidden")
    FORBIDDEN("forbidden", "This account does not have access to contextual translation."),

    @SerialName("rateLimited")
    RATE_LIMITED("rateLimited", "Contextual translation is temporarily rate limited. Try again later."),

    @SerialName("networkUnavailable")
    NETWORK_UNAVAILABLE("networkUnavailable", "A network connection is required for contextual translation."),

    @SerialName("timeout")
    TIMEOUT("timeout", "Contextual translation timed out. Try again."),

    @SerialName("serverError")
    SERVER_ERROR("serverError", "The contextual translation service is temporarily unavailable."),

    @SerialName("cancelled")
    CANCELLED("cancelled", "Contextual translation was cancelled."),

    @SerialName("busy")
    BUSY("busy", "Another context analysis is already queued. Try again when it finishes."),

    @SerialName("decodingFailure")
    DECODING_FAILURE("decodingFailure", "The service returned an unusable response."),

    @SerialName("invalidOutput")
    INVALID_OUTPUT("invalidOutput", "The service returned an unusable response."),

    @SerialName("persistence")
    PERSISTENCE("persistence", "The analysis could not be saved. Your previous result is unchanged."),

    @SerialName("unknown")
    UNKNOWN("unknown", "Context analysis failed for an unknown reason."),

    @SerialName("cloudOutcomeUnknown")
    CLOUD_OUTCOME_UNKNOWN(
        "cloudOutcomeUnknown",
        "The provider may have processed this request. It will not be sent again automatically. Your allowance was released.",
    ),

    @SerialName("cloudResultExpired")
    CLOUD_RESULT_EXPIRED(
        "cloudResultExpired",
        "This cloud result has expired. Select the text again to make a new request.",
    ),

    @SerialName("trialExhausted")
    TRIAL_EXHAUSTED("trialExhausted", "You have used all free contextual translation requests."),

    /** `429 MONTHLY_LIMIT_REACHED`: the contextual translations of Premium for this calendar month are spent. */
    @SerialName("monthlyLimitReached")
    MONTHLY_LIMIT_REACHED(
        "monthlyLimitReached",
        "You have used all contextual translations for this month. New ones start on the 1st.",
    ),

    /** `429 QUESTION_LIMIT_REACHED` of `v1/sentence-questions`: the daily question quota is spent. */
    @SerialName("questionLimitReached")
    QUESTION_LIMIT_REACHED("questionLimitReached", "You have used today's questions. More tomorrow."),

    /** `429 DAILY_ATTEMPTS_REACHED`: the person's model requests of the day, the failed ones included, are spent. */
    @SerialName("dailyAttemptsReached")
    DAILY_ATTEMPTS_REACHED("dailyAttemptsReached", "Too many requests today. Try again tomorrow."),

    /** `426 UPDATE_REQUIRED`: the backend no longer serves this version of the app. */
    @SerialName("updateRequired")
    UPDATE_REQUIRED(
        "updateRequired",
        "This version of the app is no longer supported. Update the app to continue.",
    ),
    ;

    /** Whether signing in or enabling cloud analysis fixes the failure, rather than another attempt. */
    val needsSetup: Boolean get() = this == MISSING_CONFIGURATION || this == UNAUTHORIZED

    /** The free requests are used up for good: only Premium gives more, so the screens show it. */
    val needsPremium: Boolean get() = this == TRIAL_EXHAUSTED

    /**
     * The model requests of the account are used up, for good, for the month or for the day, or this version of the app
     * is no longer served: the next request is refused too, so the automatic translation of a book stops instead of
     * asking sentence after sentence.
     */
    val stopsAutomaticTranslation: Boolean
        get() = this == TRIAL_EXHAUSTED || this == MONTHLY_LIMIT_REACHED || this == DAILY_ATTEMPTS_REACHED ||
            this == UPDATE_REQUIRED

    /** Another attempt may succeed now, which it cannot for want of an account or before a used-up limit starts anew. */
    val allowsRetry: Boolean
        get() = !needsSetup && !stopsAutomaticTranslation && this != QUESTION_LIMIT_REACHED

    companion object {
        fun fromRawValue(rawValue: String): ContextAnalysisError? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

class ContextAnalysisException(val error: ContextAnalysisError) :
    Exception(error.userMessage),
    LocalizableFailure {
    override val text = LocalizableMessage(error.userMessage)
}
