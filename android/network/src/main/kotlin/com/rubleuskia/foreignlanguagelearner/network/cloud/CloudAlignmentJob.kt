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
    /** The app's id of the book, which the import of the result repeats when it adds the book to the library. */
    @SerialName("personal_book_id") val personalBookId: String? = null,
    /** Own files that failed with [CATALOG_BOOK]: the prepared catalog book they are. */
    @SerialName("catalog_book_id") val catalogBookId: String? = null,
    /** Waiting jobs: the place among the jobs waiting for an alignment server, 1 being the next to start. */
    @SerialName("queue_position") val queuePosition: Int? = null,
    /** Waiting jobs: every alignment server is processing another book. */
    @SerialName("workers_busy") val workersBusy: Boolean? = null,
    /** Jobs owed processing: the server's estimate of the seconds until the result, waiting included. */
    @SerialName("remaining_seconds") val remainingSeconds: Long? = null,
    /** Own files only: the bytes the upload and the result of this job hold of the person's cloud storage. */
    @SerialName("stored_bytes") val storedBytes: Long? = null,
) {
    val id: String get() = jobId
    val state: CloudAlignmentStatus get() = CloudAlignmentStatus.from(status)
    val terminal: Boolean get() = state.terminal
    val succeeded: Boolean get() = state.succeeded

    /** The files were the provider's recording of a prepared catalog book: nothing was aligned, the book is taken there. */
    val isCatalogBook: Boolean get() = errorCode == CATALOG_BOOK

    /** The English key the UI localizes. */
    val statusText: String get() = statusMessage.key

    /** The status key and, for a waiting job, its queue place as the format argument (`CloudAlignmentJob.statusText` on iOS). */
    val statusMessage: StatusMessage get() {
        if (isCatalogBook) return StatusMessage(IN_CATALOG, null)
        val position = queuePosition
        if (state == CloudAlignmentStatus.QUEUED && position != null) {
            if (workersBusy == true) return StatusMessage(BUSY, position)
            if (position > 1) return StatusMessage(POSITION, position)
        }
        return StatusMessage(state.text, null)
    }

    /** Whole minutes left, rounded up, while the job is owed processing and the server has an estimate. */
    val remainingMinutes: Long? get() = remainingSeconds?.takeIf {
        !terminal
    }?.let { maxOf(1, (it + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE) }

    data class StatusMessage(val key: String, val position: Int?)

    companion object {
        const val BUSY = "All alignment servers are busy. Your book is #%d in the queue."
        const val POSITION = "Waiting in queue: #%d"
        const val REMAINING = "About %@ left"
        const val CATALOG_BOOK = "CATALOG_BOOK"
        const val IN_CATALOG = "This book is already in the catalog, with its audio and text synchronized."
        private const val SECONDS_PER_MINUTE = 60L
    }
}

@Serializable
data class CloudAlignmentJobs(val jobs: List<CloudAlignmentJob>, val cursor: String? = null)

/** What `POST …/{id}/upload` returns: the presigned PUT and the headers the signature covers. */
@Serializable
data class CloudAlignmentUpload(val url: String, val headers: Map<String, String>)

/**
 * What the person has used of the limits on own books (`GET /v1/book-alignments/usage`). Without Premium the limits
 * are those Premium gives, and the storage is what the cloud still holds.
 */
@Serializable
data class CloudAlignmentUsage(
    /** Seconds of audio synchronized this month, of the hours of Premium. */
    @SerialName("audio_seconds") val audioSeconds: Used,
    /** Own books sent for synchronization today. */
    @SerialName("jobs_today") val jobsToday: Used,
    /** Bytes of uploads and results in the cloud. */
    @SerialName("storage_bytes") val storageBytes: Used,
    /** Unix seconds of the start of the next month, when the hours start anew. */
    @SerialName("hours_reset_at") val hoursResetAt: Long,
) {
    /** A limit and what is used of it; [used] may pass [limit]. */
    @Serializable
    data class Used(val limit: Long, val used: Long)
}
