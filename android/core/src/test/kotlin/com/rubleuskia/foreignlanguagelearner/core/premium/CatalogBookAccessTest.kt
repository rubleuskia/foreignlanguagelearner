package com.rubleuskia.foreignlanguagelearner.core.premium

import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess.GRACE_SECONDS
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess.State
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The rule that closes catalog books when Premium has ended; iOS tests the same cases. */
class CatalogBookAccessTest {
    private val checked = 1_800_000_000L
    private val expires = checked + 30 * DAY

    private fun snapshot(
        premium: Boolean = true,
        premiumExpiresAt: Long? = expires,
        free: List<String> = listOf("free-book"),
        clock: Long = checked,
    ) = PremiumSnapshot(premium, premiumExpiresAt, free, checkedAt = checked, clock = clock)

    private fun state(snapshot: PremiumSnapshot?, now: Long, id: String? = "lalka") =
        CatalogBookAccess.state(id, snapshot, now)

    @Test
    fun `own books and videos are always open`() {
        assertEquals(State.OPEN, state(snapshot(premium = false, premiumExpiresAt = null), checked, id = null))
        assertEquals(State.OPEN, state(snapshot(), expires + 365 * DAY, id = null))
    }

    @Test
    fun `a guest and an operator have no snapshot and nothing closes`() {
        assertEquals(State.OPEN, state(null, checked))
    }

    @Test
    fun `a free book stays open without Premium`() {
        val ended = snapshot(premium = false, premiumExpiresAt = null)
        assertEquals(State.OPEN, state(ended, checked, id = "free-book"))
        assertEquals(State.OPEN, state(snapshot(), expires + 365 * DAY, id = "free-book"))
        assertEquals(State.PREMIUM_ENDED, state(ended, checked))
    }

    @Test
    fun `active Premium keeps catalog books open`() {
        assertEquals(State.OPEN, state(snapshot(), checked))
        assertEquals(State.OPEN, state(snapshot(), expires))
    }

    @Test
    fun `books stay open for seven days past the stored end`() {
        assertEquals(7 * DAY, GRACE_SECONDS)
        assertEquals(State.OPEN, state(snapshot(), expires + 1))
        assertEquals(State.OPEN, state(snapshot(), expires + GRACE_SECONDS))
    }

    @Test
    fun `past the grace the app has to ask the backend`() {
        assertEquals(State.NEEDS_CHECK, state(snapshot(), expires + GRACE_SECONDS + 1))
    }

    @Test
    fun `Premium the backend reported as ended closes the books at once`() {
        val ended = snapshot(premium = false, premiumExpiresAt = null)
        assertEquals(State.PREMIUM_ENDED, state(ended, checked))
        // Whatever the clock says: the answer is the backend's.
        assertEquals(State.PREMIUM_ENDED, state(ended, checked - 365 * DAY))
        assertEquals(State.PREMIUM_ENDED, state(snapshot(premium = false), checked))
    }

    @Test
    fun `a clock set back does not reopen books`() {
        val seen = snapshot(clock = expires + GRACE_SECONDS + 1)
        assertEquals(State.NEEDS_CHECK, state(seen, checked))
        assertEquals(State.NEEDS_CHECK, state(seen, expires))
        // The stored clock only ever helps the later time.
        assertEquals(State.OPEN, state(snapshot(clock = checked), expires))
    }

    @Test
    fun `without a stored end the grace counts from the answer`() {
        val open = snapshot(premiumExpiresAt = null)
        assertEquals(State.OPEN, state(open, checked + GRACE_SECONDS))
        assertEquals(State.NEEDS_CHECK, state(open, checked + GRACE_SECONDS + 1))
    }

    @Test
    fun `Premium is known from the last answer until its grace ends`() {
        assertEquals(null, CatalogBookAccess.knownPremium(null, checked))
        assertEquals(false, CatalogBookAccess.knownPremium(snapshot(premium = false), checked))
        assertEquals(true, CatalogBookAccess.knownPremium(snapshot(), expires + GRACE_SECONDS))
        // It may have been renewed since: nothing is known.
        assertEquals(null, CatalogBookAccess.knownPremium(snapshot(), expires + GRACE_SECONDS + 1))
    }

    @Test
    fun `the clock of a snapshot only moves forward`() {
        val stored = snapshot(clock = checked + 100)
        assertEquals(checked + 200, stored.seenAt(checked + 200).clock)
        assertEquals(stored, stored.seenAt(checked + 50))
        assertEquals(stored, stored.seenAt(checked + 100))
    }

    @Test
    fun `the snapshot is stored under the names of the backend`() {
        val json = Json { explicitNulls = false }
        val serializer = PremiumSnapshot.serializer()
        assertEquals(
            """{"premium":true,"free_catalog_books":["a"],"checked_at":$checked,"clock":$checked}""",
            json.encodeToString(serializer, snapshot(premiumExpiresAt = null, free = listOf("a"))),
        )
        assertEquals(snapshot(), json.decodeFromString(serializer, json.encodeToString(serializer, snapshot())))
    }

    /** The numbers of the plans stay on the device with the answer: the pages need them offline. */
    @Test
    fun `the snapshot keeps the numbers of the plans and the requests left`() {
        val json = Json { explicitNulls = false }
        val serializer = PremiumSnapshot.serializer()
        val limits = PlanLimits(
            trialRequests = 100,
            premiumRequests = 5000,
            questionsPerDay = 30,
            pageSentencesPerRequest = 3,
            alignmentHours = 20,
            alignmentsPerDay = 10,
            storageGigabytes = 10,
            downloadGigabytesPerDay = 5,
        )
        val stored = snapshot().copy(
            limits = limits,
            modelRequests = ModelRequests(5000, 40, 4960, checked + DAY),
            onSale = true,
        )
        val text = json.encodeToString(serializer, stored)
        assertEquals(
            true,
            text.contains(""""limits":{"trial_requests":100,"premium_requests":5000,"questions_per_day":30,"""),
        )
        val requests = """"model_requests":{"limit":5000,"used":40,"remaining":4960,"resets_at":${checked + DAY}}"""
        assertEquals(true, text.contains(requests))
        assertEquals(true, text.contains(""""on_sale":true"""))
        assertEquals(stored, json.decodeFromString(serializer, text))
        // A snapshot written before the numbers came has none, and nothing is offered from it.
        val old = json.decodeFromString(
            serializer,
            """{"premium":true,"free_catalog_books":[],"checked_at":1,"clock":1}""",
        )
        assertEquals(null, old.limits)
        assertEquals(null, old.modelRequests)
        assertEquals(false, old.onSale)
    }

    private companion object {
        const val DAY = 24 * 60 * 60L
    }
}
