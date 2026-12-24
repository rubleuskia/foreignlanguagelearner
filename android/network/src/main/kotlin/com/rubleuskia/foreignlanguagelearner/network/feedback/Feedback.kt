package com.rubleuskia.foreignlanguagelearner.network.feedback

import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class FeedbackStatus {
    @SerialName("pending")
    PENDING,

    @SerialName("answered")
    ANSWERED,
}

/** A message sent from Settings and, once it is answered, the answer. */
@Serializable
data class FeedbackMessage(
    val id: String,
    val text: String,
    val status: FeedbackStatus,
    @SerialName("created_at") val createdAt: Long,
    val answer: String? = null,
    @SerialName("answered_at") val answeredAt: Long? = null,
)

/** `GET /v1/feedback`: the account's messages, newest first, and how many may wait for an answer at once. */
@Serializable
data class FeedbackList(
    @SerialName("pending_limit") val pendingLimit: Int,
    val items: List<FeedbackMessage>,
) {
    val limitReached: Boolean get() = items.count { it.status == FeedbackStatus.PENDING } >= pendingLimit
}

/** Body of `POST /v1/feedback`. The identifier makes a repeated request idempotent. */
@Serializable
data class FeedbackDraft(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("feedback_id") val feedbackId: String,
    val text: String,
    val client: SyncReport.Client,
) {
    companion object {
        const val SCHEMA_VERSION = 1

        /** UTF-16 units, as the server counts them. */
        const val MAXIMUM_LENGTH = 2000

        /** The text as it is sent: trimmed, without control characters the server rejects. */
        fun clean(text: String): String = text.filter { !it.isISOControl() || it == '\n' || it == '\t' }.trim()
    }
}
