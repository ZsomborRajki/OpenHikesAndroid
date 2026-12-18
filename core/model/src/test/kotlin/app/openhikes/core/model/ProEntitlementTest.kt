package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProEntitlementTest {
    @Test
    fun aFreeStyleIsAlwaysSelectable() {
        for (entitlement in ProEntitlement.entries) {
            assertThat(entitlement.allows(MapStyleCatalog.openHikesTerrain)).isTrue()
            assertThat(entitlement.tapAction(MapStyleCatalog.openHikesTerrain)).isEqualTo(MapStyleTapAction.SELECT)
        }
    }

    @Test
    fun aProStyleIsSelectedUnlockedOrWaitedFor() {
        val dark = MapStyleCatalog.openHikesDark

        assertThat(ProEntitlement.ENTITLED.tapAction(dark)).isEqualTo(MapStyleTapAction.SELECT)
        assertThat(ProEntitlement.NOT_ENTITLED.tapAction(dark)).isEqualTo(MapStyleTapAction.UNLOCK)
        assertThat(ProEntitlement.UNKNOWN.tapAction(dark)).isEqualTo(MapStyleTapAction.WAIT)
        assertThat(ProEntitlement.NOT_ENTITLED.allows(dark)).isFalse()
    }

    @Test
    fun billingPeriodsParseAsPlaySpellsThem() {
        assertThat(ProBillingPeriod.parse("P1M")).isEqualTo(ProSubscription.BILLING_PERIOD)
        assertThat(ProBillingPeriod.parse("P7D")).isEqualTo(ProBillingPeriod(7, ProBillingPeriod.Unit.DAY))
        assertThat(ProBillingPeriod.parse("P1W")).isEqualTo(ProBillingPeriod(1, ProBillingPeriod.Unit.WEEK))
        assertThat(ProBillingPeriod.parse("P1Y")).isEqualTo(ProBillingPeriod(1, ProBillingPeriod.Unit.YEAR))
        assertThat(ProBillingPeriod.parse("P1M2D")).isNull()
        assertThat(ProBillingPeriod.parse("P0M")).isNull()
        assertThat(ProBillingPeriod.parse("")).isNull()
    }
}
