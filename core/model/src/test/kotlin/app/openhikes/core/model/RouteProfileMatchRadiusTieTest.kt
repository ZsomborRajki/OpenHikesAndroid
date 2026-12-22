package app.openhikes.core.model

import app.openhikes.core.model.FollowFixtures.Spot
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * iOS's `RouteProfileMatchRadiusTieTests`: a projection on the trail is never traded for one off
 * it, and a leg in reach only outside the window around the last match is taken only when it is
 * clearly nearer than the window's own.
 */
class RouteProfileMatchRadiusTieTest {
    /** Due north for 200 m, a point every 100. */
    private val straight = RouteProfile.from(
        FollowFixtures.line(Spot(0.0), Spot(200.0), spacingMeters = 100.0)
    )

    /** 69 m beside the second leg, and 83 m from the first leg's end. */
    private val besideSecondLeg = FollowFixtures.coordinate(Spot(146.0, east = 69.0))

    @Test
    fun aFixOnTheTrailIsNotAnsweredOffItByContinuity() {
        for (reference in listOf(null, 0.0, 100.0)) {
            val match = checkNotNull(straight.nearestPoint(besideSecondLeg, nearDistanceMeters = reference))

            assertWithMessage("near $reference").that(match.offRouteMeters).isWithin(1.0).of(69.0)
            assertWithMessage("near $reference").that(match.distanceAlongRouteMeters).isWithin(1.0).of(146.0)
        }
    }

    /** 85 m from the leg that runs the hiker's way, and 70 m from the one that does not. */
    @Test
    fun aFixOnTheTrailIsNotAnsweredOffItByTheCourse() {
        val corner = RouteProfile.from(
            FollowFixtures.line(Spot(100.0, 100.0), Spot(100.0), Spot(0.0), spacingMeters = 100.0)
        )

        val match = checkNotNull(
            corner.nearestPoint(FollowFixtures.coordinate(Spot(30.0, 85.0)), headingDegrees = 160.0)
        )

        assertThat(match.offRouteMeters).isWithin(1.0).of(70.0)
        assertThat(match.distanceAlongRouteMeters).isWithin(1.0).of(15.0)
    }

    @Test
    fun aPreferredStretchOffTheTrailDoesNotWinOverAProjectionOnIt() {
        val match = checkNotNull(straight.nearestPoint(besideSecondLeg, preferDistance = { it <= 101.0 }))

        assertThat(match.offRouteMeters).isWithin(1.0).of(69.0)
    }

    @Test
    fun twoProjectionsOnTheTrailStillTie() {
        val fix = FollowFixtures.coordinate(Spot(141.0, 60.0))

        val match = checkNotNull(straight.nearestPoint(fix, nearDistanceMeters = 0.0))

        assertThat(match.distanceAlongRouteMeters).isWithin(1.0).of(100.0)
        assertThat(match.offRouteMeters).isWithin(1.0).of(72.7)
    }

    @Test
    fun offTheTrailTheTieKeepsItsWholeTolerance() {
        val fix = FollowFixtures.coordinate(Spot(146.0, 80.0))

        val match = checkNotNull(straight.nearestPoint(fix, nearDistanceMeters = 0.0))

        assertThat(match.distanceAlongRouteMeters).isWithin(1.0).of(100.0)
        assertThat(match.offRouteMeters).isWithin(1.0).of(92.3)
    }

    /** 78 m from the way out, and 73 m from the way back 4 km further along. */
    @Test
    fun aWayBackOutsideTheWindowAndTiedWithTheWayOutDoesNotTakeTheFollow() {
        val trail = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 3_000.0, apartMeters = 5.0))
        val viewpoint = FollowFixtures.coordinate(Spot(1_000.0, 78.0))

        for (course in listOf(null, 90.0)) {
            val match = checkNotNull(
                trail.nearestPoint(viewpoint, nearDistanceMeters = 1_000.0, headingDegrees = course)
            )

            assertWithMessage("course $course").that(match.distanceAlongRouteMeters).isWithin(1.0).of(1_000.0)
            assertWithMessage("course $course").that(match.offRouteMeters).isWithin(1.0).of(78.0)
        }
    }

    /** 100 m from the way out, and 70 m from the way back: nearer by more than the tolerance. */
    @Test
    fun aWayBackOutsideTheWindowAndClearlyNearerIsWhereTheHikerIs() {
        val trail = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 3_000.0, apartMeters = 30.0))

        val match = checkNotNull(
            trail.nearestPoint(FollowFixtures.coordinate(Spot(1_000.0, 100.0)), nearDistanceMeters = 1_000.0)
        )

        assertThat(match.distanceAlongRouteMeters)
            .isWithin(FollowFixtures.LAG_METERS)
            .of(trail.totalDistanceMeters - 1_000.0)
        assertThat(match.offRouteMeters).isWithin(3.0).of(70.0)
    }
}
