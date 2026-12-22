package com.rubleuskia.foreignlanguagelearner.core.account

import java.security.MessageDigest

/**
 * Who owns the learning data currently on screen: the device guest or a signed-in account.
 * Mirrors `AccountProfile` in the iOS app, including the directory-safe identifier of a Google account.
 */
data class AccountProfile(
    val id: String,
    val provider: Provider,
    val email: String? = null,
    val name: String? = null,
) {
    enum class Provider { GUEST, GOOGLE }

    val isGuest: Boolean get() = provider == Provider.GUEST

    companion object {
        const val GUEST_ID = "guest"
        val guest = AccountProfile(id = GUEST_ID, provider = Provider.GUEST)

        /** The identifier never contains the raw provider subject: it is the first 16 bytes of SHA-256("google|subject"). */
        fun google(subject: String, email: String?, name: String?): AccountProfile {
            val digest = MessageDigest.getInstance("SHA-256").digest("google|$subject".toByteArray(Charsets.UTF_8))
            val hex = digest.take(ID_DIGEST_BYTES).joinToString("") { "%02x".format(it) }
            return AccountProfile(id = "google-$hex", provider = Provider.GOOGLE, email = email, name = name)
        }

        private const val ID_DIGEST_BYTES = 16
    }
}
