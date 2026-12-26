package com.rubleuskia.foreignlanguagelearner.premium

import java.text.NumberFormat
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

    /**
     * Only the plain price of a base plan is sold: an offer with a trial or a discount has more phases,
     * and the app does not explain them.
     */
    fun of(productId: String, offers: List<PlayOffer>, locale: Locale = Locale.getDefault()): List<PremiumPlan> =
        offers.groupBy { it.basePlanId }.values.mapNotNull { plan ->
            val offer = plan.firstOrNull { it.phases.size == 1 } ?: return@mapNotNull null
            val regular = offer.phases.single()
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
            )
        }

    private fun monthly(phase: PlayOffer.Phase, locale: Locale): String {
        val format = NumberFormat.getCurrencyInstance(locale)
        format.currency = Currency.getInstance(phase.currency)
        return format.format(phase.priceMicros / MICROS / MONTHS)
    }
}
