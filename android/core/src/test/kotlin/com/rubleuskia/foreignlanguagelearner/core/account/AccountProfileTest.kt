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

    @Test
    fun `guest is the fixed profile`() {
        assertTrue(AccountProfile.guest.isGuest)
        assertEquals("guest", AccountProfile.guest.id)
    }
}
