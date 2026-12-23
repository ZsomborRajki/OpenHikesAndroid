package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class JunctionAnnouncerTest {
    @Test
    fun trackingKeepsTheWayWalkedAndWarnsOfWhatIsStillAheadOnceAdvancedAgain() {
        val announcer = JunctionAnnouncer(
            listOf(TrailJunction(500.0, JunctionManeuver.KEEP_LEFT, JunctionManeuver.TURN_RIGHT))
        )
        announcer.advance(640.0, isOnTrail = true)
        assertThat(announcer.advance(620.0, isOnTrail = true)?.isImminent).isFalse()

        announcer.track(600.0, isOnTrail = true)
        assertThat(announcer.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)

        // Said before the warnings went off, and said again now that they are back.
        assertThat(announcer.advance(590.0, isOnTrail = true)?.maneuver).isEqualTo(JunctionManeuver.TURN_RIGHT)
    }

    @Test
    fun emitsAheadThenImminentAndRearmsAfterPassingFarAway() {
        val junctions = listOf(
            TrailJunction(
                distanceMeters = 500.0,
                towardsEnd = JunctionManeuver.KEEP_LEFT,
                towardsStart = JunctionManeuver.TURN_RIGHT
            )
        )
        val announcer = JunctionAnnouncer(junctions)

        // First fix sets anchor only.
        assertThat(announcer.advance(340.0, isOnTrail = true)).isNull()
        // Move +20 m -> direction becomes TOWARDS_END, 140 m ahead -> ahead cue.
        val firstCue = announcer.advance(360.0, isOnTrail = true)
        assertThat(firstCue).isNotNull()
        assertThat(firstCue!!.maneuver).isEqualTo(JunctionManeuver.KEEP_LEFT)
        assertThat(firstCue.isImminent).isFalse()
        assertThat(firstCue.roundedAheadValue(DistanceUnit.METRIC)).isWithin(0.01).of(140.0)

        // Duplicate within ahead window does not repeat.
        assertThat(announcer.advance(400.0, isOnTrail = true)).isNull()

        // Within 30 m -> imminent cue.
        val imminentCue = announcer.advance(475.0, isOnTrail = true)
        assertThat(imminentCue).isNotNull()
        assertThat(imminentCue!!.isImminent).isTrue()
        assertThat(imminentCue.maneuver).isEqualTo(JunctionManeuver.KEEP_LEFT)

        // Off-trail produces nothing.
        assertThat(announcer.advance(490.0, isOnTrail = false)).isNull()

        // Walk > 250 m past junction, then reverse with two fixes >= 30 m back to re-approach.
        assertThat(announcer.advance(800.0, isOnTrail = true)).isNull()
        assertThat(announcer.advance(760.0, isOnTrail = true)).isNull()
        assertThat(announcer.advance(720.0, isOnTrail = true)).isNull()
        assertThat(announcer.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)

        val returnCue = announcer.advance(640.0, isOnTrail = true)
        assertThat(returnCue).isNotNull()
        assertThat(returnCue!!.maneuver).isEqualTo(JunctionManeuver.TURN_RIGHT)
    }

    @Test
    fun holdsNextJunctionUntilFirstImminentJunctionIsReached() {
        val junctions = listOf(
            TrailJunction(distanceMeters = 500.0, towardsEnd = JunctionManeuver.TURN_LEFT, towardsStart = null),
            TrailJunction(distanceMeters = 580.0, towardsEnd = JunctionManeuver.TURN_RIGHT, towardsStart = null)
        )
        val announcer = JunctionAnnouncer(junctions, initialDirection = TrailWalkDirection.TOWARDS_END)
        val firstImminent = announcer.advance(480.0, isOnTrail = true)
        assertThat(firstImminent?.junctionIndex).isEqualTo(0)
        assertThat(firstImminent?.isImminent).isTrue()

        // Still 10 m before junction 0 -> must not jump ahead to junction 1.
        assertThat(announcer.advance(490.0, isOnTrail = true)).isNull()

        // Past junction 0 (80 m before junction 1) -> junction 1 ahead cue now fires.
        val secondAhead = announcer.advance(502.0, isOnTrail = true)
        assertThat(secondAhead?.junctionIndex).isEqualTo(1)
        assertThat(secondAhead?.isImminent).isFalse()
    }

    @Test
    fun turnDetectorIdentifiesNinetyDegreeCorner() {
        val route = listOf(
            RouteCoordinate(47.7000, 12.8000),
            RouteCoordinate(47.7005, 12.8000),
            RouteCoordinate(47.7010, 12.8000),
            RouteCoordinate(47.7010, 12.8007),
            RouteCoordinate(47.7010, 12.8014)
        )
        val junctions = RouteTurnJunctionDetector.detect(RouteProfile.from(route))
        assertThat(junctions).hasSize(1)
        assertThat(junctions.first().towardsEnd).isEqualTo(JunctionManeuver.TURN_RIGHT)
        assertThat(junctions.first().towardsStart).isEqualTo(JunctionManeuver.TURN_LEFT)
    }

    @Test
    fun turnDetectorIgnoresGeographicGapAcrossSegmentBreakAndKeepsInRunTurns() {
        // Two straight eastbound runs separated by a northward pause gap, with a vertex 9 m after the break.
        val metersPerDegLon = 111_111.0 * kotlin.math.cos(Math.toRadians(47.70))
        fun eastPoint(lat: Double, eastMeters: Double, boundary: RouteBoundary? = null) = RouteCoordinate(
            latitude = lat,
            longitude = 12.8000 + eastMeters / metersPerDegLon,
            boundary = boundary
        )

        val brokenStraightRuns = listOf(
            eastPoint(47.7000, 0.0),
            eastPoint(47.7000, 40.0),
            eastPoint(47.7000, 80.0),
            eastPoint(47.7020, 80.0, boundary = RouteBoundary.PAUSED),
            eastPoint(47.7020, 89.0),
            eastPoint(47.7020, 140.0),
            eastPoint(47.7020, 190.0)
        )
        assertThat(RouteTurnJunctionDetector.detect(RouteProfile.from(brokenStraightRuns))).isEmpty()

        // A genuine 90-degree turn well inside the second continuous run is still detected.
        val turnInSecondRun = brokenStraightRuns + listOf(
            RouteCoordinate(47.7025, 12.8000 + 190.0 / metersPerDegLon),
            RouteCoordinate(47.7030, 12.8000 + 190.0 / metersPerDegLon)
        )
        val junctions = RouteTurnJunctionDetector.detect(RouteProfile.from(turnInSecondRun))
        assertThat(junctions).hasSize(1)
        assertThat(junctions.first().towardsEnd).isEqualTo(JunctionManeuver.TURN_LEFT)
    }

    @Test
    fun hasPassedDetectsForkCrossedOrDirectionReversed() {
        val junctions = listOf(
            TrailJunction(
                distanceMeters = 500.0,
                towardsEnd = JunctionManeuver.KEEP_LEFT,
                towardsStart = JunctionManeuver.TURN_RIGHT
            )
        )
        val announcer = JunctionAnnouncer(junctions, initialDirection = TrailWalkDirection.TOWARDS_END)

        assertThat(announcer.hasPassed(0, TrailWalkDirection.TOWARDS_END, 495.0)).isFalse()
        assertThat(announcer.hasPassed(0, TrailWalkDirection.TOWARDS_END, 500.0)).isFalse()
        assertThat(announcer.hasPassed(0, TrailWalkDirection.TOWARDS_END, 505.0)).isTrue()

        // Two reversal fixes >= 30 m back flip direction to TOWARDS_START.
        announcer.advance(490.0, isOnTrail = true)
        announcer.advance(450.0, isOnTrail = true)
        announcer.advance(410.0, isOnTrail = true)
        assertThat(announcer.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)
        assertThat(announcer.hasPassed(0, TrailWalkDirection.TOWARDS_END, 410.0)).isTrue()
    }

    @Test
    fun replacingJunctionsKeepsWhatWasSaidSoALateReadNeverRepeatsAWarning() {
        val announcer = JunctionAnnouncer(
            listOf(TrailJunction(distanceMeters = 400.0, towardsEnd = JunctionManeuver.KEEP_LEFT, towardsStart = null))
        )
        assertThat(announcer.advance(250.0, isOnTrail = true)).isNull()
        assertThat(announcer.advance(265.0, isOnTrail = true)?.isImminent).isFalse()

        val updated = announcer.replacingJunctions(
            listOf(
                TrailJunction(distanceMeters = 400.4, towardsEnd = JunctionManeuver.KEEP_LEFT, towardsStart = null),
                TrailJunction(distanceMeters = 1_000.0, towardsEnd = JunctionManeuver.STRAIGHT, towardsStart = null)
            )
        )

        assertThat(updated.direction).isEqualTo(TrailWalkDirection.TOWARDS_END)
        assertThat(updated.indexOfJunctionAt(400.0)).isEqualTo(0)
        assertThat(updated.indexOfJunctionAt(398.0)).isNull()
        assertThat(updated.advance(290.0, isOnTrail = true)).isNull()
        val imminent = updated.advance(375.0, isOnTrail = true)
        assertThat(imminent?.maneuver).isEqualTo(JunctionManeuver.KEEP_LEFT)
        assertThat(imminent?.isImminent).isTrue()
        assertThat(updated.advance(390.0, isOnTrail = true)).isNull()
        val next = updated.advance(860.0, isOnTrail = true)
        assertThat(next?.junctionIndex).isEqualTo(1)
        assertThat(next?.maneuver).isEqualTo(JunctionManeuver.STRAIGHT)
    }
}
