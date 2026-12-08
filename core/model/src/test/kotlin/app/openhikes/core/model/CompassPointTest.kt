package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CompassPointTest {
    @Test
    fun eachBearingNamesTheNearestOfTheEightPoints() {
        assertThat(CompassPoint.facing(0.0)).isEqualTo(CompassPoint.NORTH)
        assertThat(CompassPoint.facing(22.4)).isEqualTo(CompassPoint.NORTH)
        assertThat(CompassPoint.facing(22.6)).isEqualTo(CompassPoint.NORTHEAST)
        assertThat(CompassPoint.facing(90.0)).isEqualTo(CompassPoint.EAST)
        assertThat(CompassPoint.facing(180.0)).isEqualTo(CompassPoint.SOUTH)
        assertThat(CompassPoint.facing(225.0)).isEqualTo(CompassPoint.SOUTHWEST)
        assertThat(CompassPoint.facing(292.0)).isEqualTo(CompassPoint.WEST)
        assertThat(CompassPoint.facing(337.6)).isEqualTo(CompassPoint.NORTH)
    }

    @Test
    fun negativeAndMultiTurnBearingsWrapAround() {
        assertThat(CompassPoint.facing(-90.0)).isEqualTo(CompassPoint.WEST)
        assertThat(CompassPoint.facing(-1.0)).isEqualTo(CompassPoint.NORTH)
        assertThat(CompassPoint.facing(450.0)).isEqualTo(CompassPoint.EAST)
    }

    @Test
    fun nonFiniteBearingsDefaultToNorth() {
        assertThat(CompassPoint.facing(Double.NaN)).isEqualTo(CompassPoint.NORTH)
        assertThat(CompassPoint.facing(Double.POSITIVE_INFINITY)).isEqualTo(CompassPoint.NORTH)
        assertThat(CompassPoint.facing(Double.NEGATIVE_INFINITY)).isEqualTo(CompassPoint.NORTH)
    }
}
