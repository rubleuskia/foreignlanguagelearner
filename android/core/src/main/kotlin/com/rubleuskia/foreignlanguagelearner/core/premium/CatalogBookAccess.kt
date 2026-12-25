package com.rubleuskia.foreignlanguagelearner.core.premium

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What the account backend last said about Premium, kept on the device per profile so that catalog books close when
 * Premium has ended, also without a connection. A guest and an operator have none. All times are unix seconds.
 */
@Serializable
data class PremiumSnapshot(
    val premium: Boolean,
    /** Until when Premium is paid; null without Premium. */
    @SerialName("premium_expires_at") val premiumExpiresAt: Long? = null,
    /** The catalog books kept without Premium: those holding a free place and the books free for everyone. */
    @SerialName("free_catalog_books") val freeCatalogBooks: List<String>,
    /** When the backend gave this answer, by the device's clock. */
    @SerialName("checked_at") val checkedAt: Long,
    /** The latest time the device's clock has shown since: a clock set back does not move it. */
    val clock: Long,
) {
    /** The same answer after the clock was read again at [now]. */
    fun seenAt(now: Long): PremiumSnapshot = if (now > clock) copy(clock = now) else this
}

/**
 * Whether a catalog book in the library may be opened (`CatalogBookAccess` on iOS, the same rule). Books added with
 * Premium close when it ends; own books, YouTube videos and the books that hold a free place never do.
 */
object CatalogBookAccess {
    enum class State {
        OPEN,

        /** The backend said that Premium has ended. */
        PREMIUM_ENDED,

        /** Premium may have been renewed, but the app has not heard of it for [GRACE_SECONDS] past its stored end. */
        NEEDS_CHECK,
    }

    /** How long after the stored end of Premium the books stay open without an answer from the backend. */
    const val GRACE_SECONDS = 7 * 24 * 60 * 60L

    /**
     * [catalogId] is the catalog id of the book, null for an own book or a video; [snapshot] is null for a guest and
     * an operator; [now] is the device's clock in unix seconds.
     */
    fun state(catalogId: String?, snapshot: PremiumSnapshot?, now: Long): State {
        if (catalogId == null || snapshot == null || catalogId in snapshot.freeCatalogBooks) return State.OPEN
        if (!snapshot.premium) return State.PREMIUM_ENDED
        // A clock set back does not reopen books.
        val time = maxOf(now, snapshot.clock)
        val end = snapshot.premiumExpiresAt ?: snapshot.checkedAt
        return if (time <= end + GRACE_SECONDS) State.OPEN else State.NEEDS_CHECK
    }
}
