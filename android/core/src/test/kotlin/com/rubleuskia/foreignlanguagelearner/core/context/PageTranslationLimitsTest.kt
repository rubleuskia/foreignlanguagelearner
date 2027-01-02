package com.rubleuskia.foreignlanguagelearner.core.context

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What `POST /v1/page-translations` takes in one request, and which failures say that the requests ran out. */
class PageTranslationLimitsTest {
    @Test
    fun `a sentence of a page request is not blank and at most 1400 units`() {
        assertTrue(PageTranslationLimits.accepts("Ala ma kota."))
        assertTrue(PageTranslationLimits.accepts("a".repeat(1400)))
        assertFalse(PageTranslationLimits.accepts("a".repeat(1401)))
        assertFalse(PageTranslationLimits.accepts(" \n"))
        assertFalse(PageTranslationLimits.accepts(""))
    }

    @Test
    fun `a request takes at most 24 sentences and 2000 units together`() {
        assertTrue(PageTranslationLimits.fit(List(24) { "Zdanie." }))
        assertFalse(PageTranslationLimits.fit(List(25) { "Zdanie." }))
        assertTrue(PageTranslationLimits.fit(listOf("a".repeat(1000), "b".repeat(1000))))
        assertFalse(PageTranslationLimits.fit(listOf("a".repeat(1000), "b".repeat(1001))))
        assertFalse(PageTranslationLimits.fit(emptyList()))
        assertFalse(PageTranslationLimits.fit(listOf("Zdanie.", " ")))
    }

    /** The units are UTF-16 code units, as the server counts them. */
    @Test
    fun `a character outside the basic plane counts as two units`() {
        assertTrue(PageTranslationLimits.accepts("\uD83D\uDE00".repeat(700)))
        assertFalse(PageTranslationLimits.accepts("\uD83D\uDE00".repeat(701)))
    }

    @Test
    fun `used up requests are limits that another attempt cannot lift`() {
        val out = listOf(
            ContextAnalysisError.TRIAL_EXHAUSTED,
            ContextAnalysisError.MONTHLY_LIMIT_REACHED,
            ContextAnalysisError.DAILY_ATTEMPTS_REACHED,
            ContextAnalysisError.UPDATE_REQUIRED,
        )
        assertEquals(out, ContextAnalysisError.entries.filter { it.stopsAutomaticTranslation })
        for (error in out) assertFalse(error.allowsRetry, error.name)
        assertEquals(
            listOf(ContextAnalysisError.TRIAL_EXHAUSTED),
            ContextAnalysisError.entries.filter { it.needsPremium },
        )
        assertEquals(
            "Too many requests today. Try again tomorrow.",
            ContextAnalysisError.DAILY_ATTEMPTS_REACHED.userMessage,
        )
        assertEquals("dailyAttemptsReached", ContextAnalysisError.DAILY_ATTEMPTS_REACHED.rawValue)
        assertTrue(ContextAnalysisError.NETWORK_UNAVAILABLE.allowsRetry)
    }
}
