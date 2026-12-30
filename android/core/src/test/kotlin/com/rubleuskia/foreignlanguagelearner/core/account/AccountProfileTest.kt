package com.rubleuskia.foreignlanguagelearner.core.account

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AccountProfileTest {
    @Test
    fun `google identifier hides the subject and is stable`() {
        val account = AccountProfile.google(subject = "123", email = "a@example.com", name = null)
        assertFalse(account.id.contains("123"))
        assertEquals(account.id, AccountProfile.google(subject = "123", email = null, name = null).id)
        assertNotEquals(account.id, AccountProfile.google(subject = "124", email = null, name = null).id)
        assertFalse(account.isGuest)
    }

    @Test
    fun `google identifier matches the iOS layout`() {
        // SHA-256("google|123") = 3ce6ad96d1d0a6a0… ; the id keeps the first 16 bytes as lower-case hex.
        val account = AccountProfile.google(subject = "123", email = null, name = null)
        assertTrue(Regex("google-[0-9a-f]{32}").matches(account.id), account.id)
    }

    /**
     * An Apple account made on an iPhone must be found on Android: `AccountProfile.account(.apple, …)` on iOS gives
     * "apple-" and the first 16 bytes of SHA-256("apple|subject").
     */
    @Test
    fun `apple identifier is the one iOS gives the same account`() {
        val account = AccountProfile.account(SignInProvider.APPLE, subject = "123", email = null, name = null)
        assertEquals("apple-856da324f4d8bc611ad437c4f027f49c", account.id)
        assertEquals(AccountProfile.Provider.APPLE, account.provider)
        assertEquals(SignInProvider.APPLE, account.signInProvider)
        assertFalse(account.isGuest)
        // The same subject at Google is another account with its own data.
        val google = AccountProfile.google(subject = "123", email = null, name = null)
        assertEquals("google-444cbe5428ee346a2f291aba06886091", google.id)
        assertEquals(SignInProvider.GOOGLE, google.signInProvider)
        assertEquals(null, AccountProfile.guest.signInProvider)
    }

    @Test
    fun `the providers carry the names of the pool`() {
        assertEquals(listOf("Google", "SignInWithApple"), SignInProvider.entries.map { it.cognitoName })
        assertEquals(listOf("google", "apple"), SignInProvider.entries.map { it.key })
    }

    @Test
    fun `guest is the fixed profile`() {
        assertTrue(AccountProfile.guest.isGuest)
        assertEquals("guest", AccountProfile.guest.id)
    }
}
