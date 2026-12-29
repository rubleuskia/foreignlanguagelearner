package com.rubleuskia.foreignlanguagelearner.core.account

import java.security.MessageDigest

/**
 * Who owns the learning data currently on screen: the device guest or a signed-in account.
 * Mirrors `AccountProfile` in the iOS app, including the directory-safe identifier of an account, so the same Google or
 * Apple account has the same profile identifier in both apps.
 */
data class AccountProfile(
    val id: String,
    val provider: Provider,
    val email: String? = null,
    val name: String? = null,
) {
    enum class Provider { GUEST, GOOGLE, APPLE }

    val isGuest: Boolean get() = provider == Provider.GUEST

    /** What the account signed in with; null for the guest. */
    val signInProvider: SignInProvider? get() = SignInProvider.entries.firstOrNull { it.profile == provider }

    companion object {
        const val GUEST_ID = "guest"
        val guest = AccountProfile(id = GUEST_ID, provider = Provider.GUEST)

        /**
         * The identifier never contains the raw provider subject: it is the provider and the first 16 bytes of
         * SHA-256("provider|subject"), `google-…` or `apple-…`.
         */
        fun account(provider: SignInProvider, subject: String, email: String?, name: String?): AccountProfile {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("${provider.key}|$subject".toByteArray(Charsets.UTF_8))
            val hex = digest.take(ID_DIGEST_BYTES).joinToString("") { "%02x".format(it) }
            return AccountProfile(id = "${provider.key}-$hex", provider = provider.profile, email = email, name = name)
        }

        fun google(subject: String, email: String?, name: String?): AccountProfile =
            account(SignInProvider.GOOGLE, subject, email, name)

        private const val ID_DIGEST_BYTES = 16
    }
}
