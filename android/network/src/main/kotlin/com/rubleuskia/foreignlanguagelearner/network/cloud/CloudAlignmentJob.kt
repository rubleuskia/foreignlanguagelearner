package com.rubleuskia.foreignlanguagelearner.network.cloud

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The states of a cloud alignment (`CloudAlignmentJob.status`); [UNKNOWN] keeps a state this build does not know. */
enum class CloudAlignmentStatus(val rawValue: String, val text: String) {
    AWAITING_UPLOAD("awaiting_upload", "Ready to upload"),
    UPLOADED("uploaded", "Artifacts uploaded"),
    QUEUED("queued", "Waiting in queue"),
    DOWNLOADING("downloading", "Loading artifacts"),
    PREPARING("preparing", "Preparing audio and text"),
    ALIGNING("aligning", "Aligning book"),
    VALIDATING("validating", "Checking alignment"),
    PUBLISHING("publishing", "Saving synchronized book"),
    SUCCEEDED("succeeded", "Alignment complete"),
    SUCCEEDED_WITH_REVIEW("succeeded_with_review", "Alignment complete — review recommended"),
    FAILED("failed", "Alignment failed"),
    UNKNOWN("", "Checking status"),
    ;

    val terminal: Boolean get() = this == SUCCEEDED || this == SUCCEEDED_WITH_REVIEW || this == FAILED
    val succeeded: Boolean get() = this == SUCCEEDED || this == SUCCEEDED_WITH_REVIEW

    companion object {
        fun from(
            rawValue: String,
        ): CloudAlignmentStatus = entries.firstOrNull { it.rawValue == rawValue && it != UNKNOWN } ?: UNKNOWN
    }
}

/** One alignment request as the backend reports it (`POST /v1/book-alignments`, `GET …/{id}`, catalog imports). */
@Serializable
data class CloudAlignmentJob(
    @SerialName("job_id") val jobId: String,
    val title: String,
    val language: String,
    val status: String,
    val progress: Int,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("created_at") val createdAt: Long? = null,
    /** The own-book place this alignment already holds. */
    @SerialName("personal_book_id") val personalBookId: String? = null,
) {
    val id: String get() = jobId
    val state: CloudAlignmentStatus get() = CloudAlignmentStatus.from(status)
    val terminal: Boolean get() = state.terminal
    val succeeded: Boolean get() = state.succeeded

    /** The English key the UI localizes. */
    val statusText: String get() = state.text
}

@Serializable
data class CloudAlignmentJobs(val jobs: List<CloudAlignmentJob>, val cursor: String? = null)

/** What `POST …/{id}/upload` returns: the presigned PUT and the headers the signature covers. */
@Serializable
data class CloudAlignmentUpload(val url: String, val headers: Map<String, String>)
