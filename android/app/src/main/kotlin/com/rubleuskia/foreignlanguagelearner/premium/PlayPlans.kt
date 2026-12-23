package com.rubleuskia.foreignlanguagelearner.premium

import java.text.NumberFormat
import java.time.Period
import java.util.Currency
import java.util.Locale

/** An offer of a Play subscription in the terms of `ProductDetails`, whose own classes only Google Play can create. */
data class PlayOffer(
    val basePlanId: String,
    val token: String,
    /** In the order they are paid; the last one repeats. */
    val phases: List<Phase>,
) {
    data class Phase(val priceMicros: Long, val currency: String, val price: String, val billingPeriod: String)
}

/** Chooses what to sell from the offers of one subscription: the monthly and the yearly base plan. */
object PlayPlans {
    private const val MICROS = 1_000_000.0
    private const val MONTHS = 12
    private const val DAYS_IN_MONTH = 30
    private const val DAYS_IN_YEAR = 365

    /** Google returns only the offers this buyer may use, so a trial that is listed is a trial that will be given. */
    fun of(productId: String, offers: List<PlayOffer>, locale: Locale = Locale.getDefault()): List<PremiumPlan> =
        offers.groupBy { it.basePlanId }.values.mapNotNull { plan ->
            val offer = plan.maxBy { trialDays(it) ?: 0 }
            val regular = offer.phases.lastOrNull() ?: return@mapNotNull null
            val period = when (regular.billingPeriod) {
                "P1M" -> PremiumPeriod.MONTH
                "P1Y" -> PremiumPeriod.YEAR
                else -> return@mapNotNull null
            }
            PremiumPlan(
                productId = productId,
                offerToken = offer.token,
                period = period,
                price = regular.price,
                monthlyPrice = if (period == PremiumPeriod.YEAR) monthly(regular, locale) else null,
                trialDays = trialDays(offer),
            )
        }

    private fun trialDays(offer: PlayOffer): Int? {
        val first = offer.phases.firstOrNull()?.takeIf { offer.phases.size > 1 && it.priceMicros == 0L } ?: return null
        val period = Period.parse(first.billingPeriod)
        return period.years * DAYS_IN_YEAR + period.months * DAYS_IN_MONTH + period.days
    }

    private fun monthly(phase: PlayOffer.Phase, locale: Locale): String {
        val format = NumberFormat.getCurrencyInstance(locale)
        format.currency = Currency.getInstance(phase.currency)
        return format.format(phase.priceMicros / MICROS / MONTHS)
    }
}
