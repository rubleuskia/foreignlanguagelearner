package com.rubleuskia.foreignlanguagelearner.core.premium

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The numbers of the free plan and of Premium, the same for every account (`library.limits` of `GET /v1/me`). The app
 * has no numbers of its own: what it shows about a plan comes from here, and a text without numbers stands in while
 * the backend has not answered yet.
 */
@Serializable
data class PlanLimits(
    /** Model requests of an account without Premium, for life. */
    @SerialName("trial_requests") val trialRequests: Int,
    /** Model requests of a month with Premium. */
    @SerialName("premium_requests") val premiumRequests: Int,
    /** Questions about sentences a day, with and without Premium. */
    @SerialName("questions_per_day") val questionsPerDay: Int,
    /** Sentences of a page translation that cost one request. */
    @SerialName("page_sentences_per_request") val pageSentencesPerRequest: Int,
    /** Hours of audio of own books synchronized a month with Premium. */
    @SerialName("alignment_hours") val alignmentHours: Int,
    /** Own books sent for synchronization a day. */
    @SerialName("alignments_per_day") val alignmentsPerDay: Int,
    /** Gigabytes of own books one person keeps in the cloud. */
    @SerialName("storage_gigabytes") val storageGigabytes: Int,
    /** Gigabytes of books a person may download a day. */
    @SerialName("download_gigabytes_per_day") val downloadGigabytesPerDay: Int,
)

/**
 * Contextual translations, word explanations, questions and page translations together (`library.model_requests`):
 * the free ones for the person's whole life, with Premium those of the calendar month.
 */
@Serializable
data class ModelRequests(
    val limit: Int,
    val used: Int,
    val remaining: Int,
    /** Unix seconds of the start of the next month with Premium; null for the free requests, which never start anew. */
    @SerialName("resets_at") val resetsAt: Long? = null,
)
