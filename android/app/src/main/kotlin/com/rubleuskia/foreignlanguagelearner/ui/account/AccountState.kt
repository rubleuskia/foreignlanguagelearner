package com.rubleuskia.foreignlanguagelearner.ui.account

import androidx.annotation.StringRes
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage

/** What the account rows and the account screen show (`AccountModel` on iOS, as one immutable value). */
data class AccountUiState(
    /** Whose learning data is on screen. */
    val profile: AccountProfile = AccountProfile.guest,
    /** A sign-in, sign-out or profile switch is in progress; the account controls are disabled meanwhile. */
    val busy: Boolean = false,
    /** False when the account is signed in locally but its cloud session ended (revoked or expired). */
    val cloudSession: Boolean = true,
    /** True while a member of the `operator` group is signed in: it picks the library routes and has no limits. */
    val isOperator: Boolean = false,
    /** The last failure; the screen localizes it. Cleared by the next action. */
    val message: LocalizableMessage? = null,
    /** What the last action left for later; unlike [message] there is nothing to retry. Cleared by the next action. */
    @StringRes val notice: Int? = null,
    /** A new account waiting for the learner's decision about the guest's data. */
    val transferOffer: AccountProfile? = null,
) {
    val status: AccountStatus
        get() = when {
            busy -> AccountStatus.SigningIn
            message != null -> AccountStatus.Error(message, profile)
            profile.isGuest -> AccountStatus.SignedOut
            else -> AccountStatus.SignedIn(profile, cloudSession, isOperator)
        }
}

/** The four states of the account section. */
sealed interface AccountStatus {
    data object SignedOut : AccountStatus

    /** A sign-in, the hosted sign-out of "switch account", a sign-out or the profile switch after one. */
    data object SigningIn : AccountStatus

    data class SignedIn(val profile: AccountProfile, val cloudSession: Boolean, val isOperator: Boolean) : AccountStatus

    /** The last action failed; [profile] is still the one on screen, so the rows stay as they were. */
    data class Error(val message: LocalizableMessage, val profile: AccountProfile) : AccountStatus
}

/**
 * The name shown for an account: the name the provider gave, else the e-mail, else the provider. Apple gives a name
 * only at the first sign-in and may give a relay address.
 */
val AccountProfile.displayName: String
    get() = name?.takeIf { it.isNotBlank() } ?: email?.takeIf { it.isNotBlank() } ?: signInProvider?.title.orEmpty()

/** Up to two initials for the avatar: the first letters of the first two words of the name, else of the e-mail. */
val AccountProfile.initials: String
    get() {
        val words = name.orEmpty().split(' ', '\u00A0').filter { it.isNotBlank() }
        val letters = when {
            words.size >= 2 -> words[0].first().toString() + words[1].first()
            words.size == 1 -> words[0].take(1)
            else -> email.orEmpty().take(1)
        }
        return letters.uppercase()
    }
