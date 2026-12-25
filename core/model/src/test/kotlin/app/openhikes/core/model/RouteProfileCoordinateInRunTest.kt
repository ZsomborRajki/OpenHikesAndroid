package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteProfileCoordinateInRunTest {
    @Test
    fun readsBetweenThePointsOfTheRun() {
        val profile = RouteProfile.from(PAUSED_ROUTE)
        val leg = profile.distances[1]

        val halfway = profile.coordinateInRun(FIRST_RUN, leg / 2)

        assertThat(halfway.latitude).isWithin(TOLERANCE_DEGREES).of(47.7005)
        assertThat(halfway.longitude).isWithin(TOLERANCE_DEGREES).of(12.8)
        assertThat(profile.coordinateInRun(FIRST_RUN, leg)).isEqualTo(profile.coordinates[1])
    }

    /** The point the hiker paused at and the one they resumed from are the same distance along. */
    @Test
    fun keepsToItsOwnSideOfAPause() {
        val profile = RouteProfile.from(PAUSED_ROUTE)
        val pause = profile.distances[2]
        assertThat(profile.distances[3]).isEqualTo(pause)

        assertThat(profile.coordinateInRun(FIRST_RUN, pause)).isEqualTo(profile.coordinates[2])
        assertThat(profile.coordinateInRun(SECOND_RUN, pause)).isEqualTo(profile.coordinates[3])
        assertThat(profile.coordinateInRun(FIRST_RUN, profile.totalDistanceMeters)).isEqualTo(profile.coordinates[2])
        assertThat(profile.coordinateInRun(SECOND_RUN, 0.0)).isEqualTo(profile.coordinates[3])
    }

    @Test
    fun givesTheEndsOfTheRunBeforeAndPastIt() {
        val profile = RouteProfile.from(PAUSED_ROUTE)

        assertThat(profile.coordinateInRun(FIRST_RUN, -5.0)).isEqualTo(profile.coordinates[0])
        assertThat(profile.coordinateInRun(SECOND_RUN, profile.totalDistanceMeters + 5.0))
            .isEqualTo(profile.coordinates[4])
    }

    @Test
    fun givesTheOnlyPointOfARunOfOne() {
        val profile = RouteProfile.from(PAUSED_ROUTE)

        assertThat(profile.coordinateInRun(1..1, 0.0)).isEqualTo(profile.coordinates[1])
        assertThat(profile.coordinateInRun(1..1, profile.totalDistanceMeters)).isEqualTo(profile.coordinates[1])
    }

    @Test
    fun readsPastPointsRecordedOnTheSpot() {
        val profile = RouteProfile.from(
            listOf(
                RouteCoordinate(47.7000, 12.8),
                RouteCoordinate(47.7010, 12.8),
                RouteCoordinate(47.7010, 12.8),
                RouteCoordinate(47.7020, 12.8)
            )
        )

        val standing = profile.coordinateInRun(0..3, profile.distances[1])
        val after = profile.coordinateInRun(0..3, (profile.distances[2] + profile.distances[3]) / 2)

        assertThat(standing).isEqualTo(profile.coordinates[1])
        assertThat(after.latitude).isWithin(TOLERANCE_DEGREES).of(47.7015)
    }

    private companion object {
        const val TOLERANCE_DEGREES = 1e-9
        val FIRST_RUN = 0..2
        val SECOND_RUN = 3..4

        /** Two legs north, a pause carried half a kilometer east, and one more leg north. */
        val PAUSED_ROUTE = listOf(
            RouteCoordinate(47.7000, 12.8000),
            RouteCoordinate(47.7010, 12.8000),
            RouteCoordinate(47.7020, 12.8000),
            RouteCoordinate(47.7020, 12.8070, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.7030, 12.8070)
        )
    }
}
