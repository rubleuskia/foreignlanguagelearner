package com.rubleuskia.foreignlanguagelearner.network.cloud

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.IOException

/**
 * What the signed-in account may still use, as `GET /v1/me` reports it. Books are counted for the person's whole life: a
 * deleted book keeps its place. Contextual translations are counted for life too, with Premium for a calendar month.
 */
@Serializable
data class LibraryAllowance(
    val premium: Boolean,
    /** Unix seconds; null without Premium. */
    @SerialName("premium_expires_at") val premiumExpiresAt: Long? = null,
    @SerialName("catalog_books") val catalogBooks: Shelf,
    /**
     * The catalog books the person keeps without Premium: those holding a free place and the books free for everyone.
     * The app stores them with the end of Premium ([snapshot]) and closes the other catalog books when it has ended.
     */
    @SerialName("free_catalog_books") val freeCatalogBooks: List<String>,
    @SerialName("personal_books") val personalBooks: Shelf,
    /** Contextual translations, word explanations and questions together. */
    @SerialName("model_requests") val modelRequests: Shelf? = null,
    /** Absent while Premium is not on sale in Google Play. */
    @SerialName("google_purchases") val purchases: Offer? = null,
) {
    /** What the device keeps of this answer, received at [now] (unix seconds). */
    fun snapshot(now: Long): PremiumSnapshot = PremiumSnapshot(
        premium = premium,
        premiumExpiresAt = premiumExpiresAt,
        freeCatalogBooks = freeCatalogBooks,
        checkedAt = now,
        clock = now,
    )

    @Serializable
    data class Shelf(val limit: Int, val used: Int, val remaining: Int)

    @Serializable
    data class Offer(
        /** Attached to a purchase, so the backend knows whose it is. */
        @SerialName("account_id") val accountId: String,
        /** Subscriptions in Play Console; the plans are their base plans. */
        val products: List<String>,
    )
}

/** Why a book cannot be added, synchronized or opened. The limits screen explains each case and the next step. */
enum class LibraryLimit(val code: String?, val userMessage: String) {
    SIGN_IN_REQUIRED(null, "Sign in to add books. Free books are counted per account."),
    CATALOG_BOOKS(
        "CATALOG_BOOK_LIMIT",
        "You have added all your free catalog books. Deleting a book does not free a place.",
    ),
    PERSONAL_BOOKS(
        "PERSONAL_BOOK_LIMIT",
        "You have added all your free own books. Deleting a book does not free a place.",
    ),

    /** Synchronizing own audio and text, which only Premium gives: refused before anything is uploaded. */
    PREMIUM_REQUIRED("PREMIUM_REQUIRED", "Synchronizing your own audio and text is part of Premium."),

    /** The month's Premium hours are used up; a book longer than the hours left fails as a job instead. */
    ALIGNMENT_HOURS(
        "ALIGNMENT_HOURS_LIMIT",
        "You have used all synchronization hours for this month. New hours start on the 1st.",
    ),

    /** The free model requests; the translation client reports them as [ContextAnalysisError.TRIAL_EXHAUSTED]. */
    MODEL_REQUESTS(null, ContextAnalysisError.TRIAL_EXHAUSTED.userMessage),

    /** A catalog book in the library that was added with Premium, which has ended since: the app closes it itself. */
    PREMIUM_ENDED(null, "This catalog book was added with Premium. Renew Premium to keep reading."),

    /** The same book while the app has not heard from the backend for a week past the stored end of Premium. */
    PREMIUM_CHECK_NEEDED(null, "Connect to the internet to check your Premium."),
    ;

    /** A book in the library that does not open; its reading progress and words stay. */
    val closesBook: Boolean get() = this == PREMIUM_ENDED || this == PREMIUM_CHECK_NEEDED

    companion object {
        fun fromCode(code: String): LibraryLimit? = entries.firstOrNull { it.code == code }

        /** Why a catalog book in that [state] does not open; null when it does. */
        fun closing(state: CatalogBookAccess.State): LibraryLimit? = when (state) {
            CatalogBookAccess.State.OPEN -> null
            CatalogBookAccess.State.PREMIUM_ENDED -> PREMIUM_ENDED
            CatalogBookAccess.State.NEEDS_CHECK -> PREMIUM_CHECK_NEEDED
        }
    }
}

class LibraryLimitException(val limit: LibraryLimit) :
    IOException(limit.userMessage),
    LocalizableFailure {
    override val text = LocalizableMessage(limit.userMessage)
}

/** Why the backend did not accept a paid purchase; asking again does not help. */
enum class PurchaseProblem {
    OTHER_ACCOUNT,
    REJECTED,
    ;

    companion object {
        fun fromCode(code: String): PurchaseProblem? = when (code) {
            "PURCHASE_ACCOUNT_CONFLICT" -> OTHER_ACCOUNT
            "INVALID_GOOGLE_PURCHASE", "UNSUPPORTED_PRODUCT", "ACCOUNT_BINDING_REQUIRED" -> REJECTED
            else -> null
        }
    }
}

class PurchaseProblemException(val problem: PurchaseProblem) : IOException("Purchase refused: $problem")
