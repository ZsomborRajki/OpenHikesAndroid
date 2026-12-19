package app.openhikes.core.common.billing

import app.openhikes.core.model.ProBillingPeriod
import app.openhikes.core.model.ProSubscription
import app.openhikes.core.testing.FakeSubscriptionStore
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProOfferSelectionTest {
    private val base = FakeSubscriptionStore.MONTHLY_BASE_PLAN
    private val trial = FakeSubscriptionStore.FREE_WEEK_TRIAL

    @Test
    fun theMonthlyBasePlanIsSoldAtPlaysPrice() {
        val offer = ProOfferSelection.select(listOf(base))

        assertThat(offer?.offerToken).isEqualTo(FakeSubscriptionStore.MONTHLY_OFFER_TOKEN)
        assertThat(offer?.formattedPrice).isEqualTo(FakeSubscriptionStore.MONTHLY_PRICE)
        assertThat(offer?.billingPeriod).isEqualTo(ProSubscription.BILLING_PERIOD)
        assertThat(offer?.freeTrial).isNull()
    }

    @Test
    fun aFreeTrialThisAccountMayHaveIsSoldAndDescribed() {
        val offer = ProOfferSelection.select(listOf(base, trial))

        assertThat(offer?.offerToken).isEqualTo(FakeSubscriptionStore.FREE_WEEK_OFFER_TOKEN)
        assertThat(offer?.freeTrial).isEqualTo(ProBillingPeriod(1, ProBillingPeriod.Unit.WEEK))
        assertThat(offer?.formattedPrice).isEqualTo(FakeSubscriptionStore.MONTHLY_PRICE)
    }

    @Test
    fun anOfferThePaywallCannotDescribeIsNeverSold() {
        val discounted = trial.copy(
            offerId = "half-price",
            offerToken = "half-price-token",
            pricingPhases = listOf(
                trial.pricingPhases[0].copy(formattedPrice = "$2.49", priceAmountMicros = 2_490_000L),
                trial.pricingPhases[1]
            )
        )
        assertThat(ProOfferSelection.select(listOf(base, discounted))?.offerToken)
            .isEqualTo(FakeSubscriptionStore.MONTHLY_OFFER_TOKEN)

        val yearly = base.copy(pricingPhases = listOf(base.pricingPhases[0].copy(billingPeriod = "P1Y")))
        assertThat(ProOfferSelection.select(listOf(yearly))).isNull()

        val otherPlan = base.copy(basePlanId = "annual")
        assertThat(ProOfferSelection.select(listOf(otherPlan))).isNull()
        assertThat(ProOfferSelection.select(emptyList())).isNull()
    }
}
