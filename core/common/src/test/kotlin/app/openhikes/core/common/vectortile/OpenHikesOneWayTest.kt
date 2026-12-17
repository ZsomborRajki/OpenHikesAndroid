package app.openhikes.core.common.vectortile

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesOneWayTest {
    @Test
    fun pointsAlongAYesWayAndTurnsRoundAgainstAMinusOneWay() {
        assertThat(OpenHikesOneWay.direction("yes")).isEqualTo(OpenHikesOneWay.Direction.FORWARD)
        assertThat(OpenHikesOneWay.direction("-1")).isEqualTo(OpenHikesOneWay.Direction.BACKWARD)
        assertThat(OpenHikesOneWay.Direction.FORWARD.rotationDegrees).isEqualTo(0f)
        assertThat(OpenHikesOneWay.Direction.BACKWARD.rotationDegrees).isEqualTo(180f)
    }

    @Test
    fun drawsNoArrowWhereTheDirectionIsMissingOrUnknown() {
        for (oneway in listOf(null, "", "no", "reversible", "alternating", "true", "1")) {
            assertThat(OpenHikesOneWay.direction(oneway)).isNull()
        }
    }

    @Test
    fun tellsAWalkersRestrictionFromRoadTraffic() {
        for (kind in listOf("footway", "path", "steps", "bridleway")) {
            assertThat(OpenHikesOneWay.audience(kind)).isEqualTo(OpenHikesOneWay.Audience.WALKERS)
        }
        // A one-way street or cycleway binds traffic, not a hiker on foot.
        for (kind in listOf("residential", "primary", "service", "living_street", "pedestrian", "track", "cycleway")) {
            assertThat(OpenHikesOneWay.audience(kind)).isEqualTo(OpenHikesOneWay.Audience.TRAFFIC)
        }
        assertThat(OpenHikesOneWay.audience("raceway")).isNull()
        assertThat(OpenHikesOneWay.audience(null)).isNull()
    }

    @Test
    fun noKindIsBothAWalkersAndTraffics() {
        val walkers = OpenHikesOneWay.Audience.WALKERS.kinds.toSet()
        assertThat(OpenHikesOneWay.Audience.TRAFFIC.kinds.filter { it in walkers }).isEmpty()
    }
}
