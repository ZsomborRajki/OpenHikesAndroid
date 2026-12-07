package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikerPositionTest {
    @Test
    fun headingsNormalizeIntoAFullTurnAndRejectNonFiniteValues() {
        assertThat(HikerPosition.normalizeHeading(-10.0)).isEqualTo(350.0)
        assertThat(HikerPosition.normalizeHeading(725.0)).isEqualTo(5.0)
        assertThat(HikerPosition.normalizeHeading(0.0)).isEqualTo(0.0)
        assertThat(HikerPosition.normalizeHeading(360.0)).isEqualTo(0.0)
        assertThat(HikerPosition.normalizeHeading(Double.NaN)).isNull()
        assertThat(HikerPosition.normalizeHeading(Double.POSITIVE_INFINITY)).isNull()
    }

    @Test
    fun headingDeltaTakesTheShortWayAcrossNorth() {
        assertThat(HikerPosition.headingDelta(350.0, 10.0)).isEqualTo(20.0)
        assertThat(HikerPosition.headingDelta(10.0, 350.0)).isEqualTo(20.0)
        assertThat(HikerPosition.headingDelta(90.0, 270.0)).isEqualTo(180.0)
        assertThat(HikerPosition.headingDelta(45.0, 45.0)).isEqualTo(0.0)
    }
}
