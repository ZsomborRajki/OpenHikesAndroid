package app.openhikes.core.common.billing

import app.openhikes.core.model.ProBillingPeriod
import app.openhikes.core.model.ProOffer
import app.openhikes.core.model.ProSubscription

/**
 * Picks the one offer the paywall describes and sells, from what Google Play offers this account.
 *
 * The paywall's words are fixed: a monthly price that renews until cancelled, and optionally a
 * free trial before it. So only offers those words describe exactly are sold. The base plan must be
 * [ProSubscription.BASE_PLAN_ID], billed every month, renewing until cancelled. A free trial on it is
 * used when Play offers this account one (Play returns only offers the account is eligible for),
 * and must be free and then go on at the base plan's own price. Any other offer, such as a
 * discounted introductory price, is ignored rather than sold under words that do not fit it.
 */
object ProOfferSelection {
    fun select(offers: List<StoreSubscriptionOffer>): ProOffer? {
        val basePlan = offers.firstOrNull { it.basePlanId == ProSubscription.BASE_PLAN_ID && it.offerId == null }
        val recurring = basePlan?.pricingPhases?.singleOrNull()?.takeIf { it.isMonthlyRenewal() } ?: return null
        val trialOffer = offers.firstNotNullOfOrNull { offer -> offer.freeTrialBefore(recurring)?.let { offer to it } }
        return ProOffer(
            offerToken = trialOffer?.first?.offerToken ?: basePlan.offerToken,
            formattedPrice = recurring.formattedPrice,
            billingPeriod = ProSubscription.BILLING_PERIOD,
            freeTrial = trialOffer?.second
        )
    }

    private fun StorePricingPhase.isMonthlyRenewal(): Boolean = recurrence == StoreRecurrence.INFINITE &&
        priceAmountMicros > 0 &&
        ProBillingPeriod.parse(billingPeriod) == ProSubscription.BILLING_PERIOD

    private fun StoreSubscriptionOffer.freeTrialBefore(recurring: StorePricingPhase): ProBillingPeriod? {
        val phases = pricingPhases.takeIf { basePlanId == ProSubscription.BASE_PLAN_ID && offerId != null }
        val trial = phases?.takeIf { it.size == 2 }?.first() ?: return null
        val then = phases[1]
        val period = ProBillingPeriod.parse(trial.billingPeriod)
        val isFreeTrial = trial.priceAmountMicros == 0L &&
            trial.recurrence == StoreRecurrence.FINITE &&
            trial.billingCycleCount >= 1
        val goesOnAtBasePrice = then.isMonthlyRenewal() && then.priceAmountMicros == recurring.priceAmountMicros
        return if (period != null && isFreeTrial && goesOnAtBasePrice) {
            period.copy(count = period.count * trial.billingCycleCount)
        } else {
            null
        }
    }
}
