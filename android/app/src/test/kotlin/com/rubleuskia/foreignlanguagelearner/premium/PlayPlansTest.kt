package com.rubleuskia.foreignlanguagelearner.premium

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class PlayPlansTest {
    private fun phase(micros: Long, period: String, price: String = "$${micros / 1_000_000.0}") =
        PlayOffer.Phase(micros, "USD", price, period)

    @Test fun eachBasePlanIsSoldOnceWithItsTrial() {
        val year = phase(39_990_000, "P1Y")
        val plans = PlayPlans.of(
            "premium",
            listOf(
                PlayOffer("monthly", "month", listOf(phase(5_990_000, "P1M"))),
                PlayOffer("yearly", "year", listOf(year)),
                PlayOffer("yearly", "year-trial", listOf(phase(0, "P1W", "Free"), year)),
            ),
            Locale.US,
        )
        assertEquals(
            listOf(
                PremiumPlan("premium", "month", PremiumPeriod.MONTH, "$5.99"),
                PremiumPlan("premium", "year-trial", PremiumPeriod.YEAR, "$39.99", "$3.33", trialDays = 7),
            ),
            plans,
        )
    }

    /** Google leaves out the trial for a buyer who already had one. */
    @Test fun usedTrialAndOtherPeriodsAreNotOffered() {
        val plans = PlayPlans.of(
            "premium",
            listOf(
                PlayOffer("yearly", "year", listOf(phase(39_990_000, "P1Y"))),
                PlayOffer("weekly", "week", listOf(phase(1_990_000, "P1W"))),
                PlayOffer("empty", "none", emptyList()),
            ),
            Locale.US,
        )
        assertEquals(listOf("year" to null), plans.map { it.offerToken to it.trialDays })
    }
}
