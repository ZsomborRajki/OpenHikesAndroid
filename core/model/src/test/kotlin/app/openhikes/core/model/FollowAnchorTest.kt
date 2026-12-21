package app.openhikes.core.model

import app.openhikes.core.model.FollowFixtures.Spot
import app.openhikes.core.model.FollowFixtures.fix
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** iOS's `OutAndBackFollowTests`, and the trails the same rule must leave alone. */
class FollowAnchorTest {
    /** A kilometer north, then back along the same path, the way back 3 m to the east. */
    private val profile = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 1_000.0, apartMeters = 3.0))
    private val halfway = profile.totalDistanceMeters / 2.0

    private class Follow(private val profile: RouteProfile, var anchor: FollowAnchor? = null) {
        fun to(fix: LocationFix): RouteProjection {
            val step = FollowAnchor.advance(anchor, profile, fix)
            anchor = step.anchor
            return checkNotNull(step.match)
        }
    }

    /** On the way out, 600 m along, with a course that has settled it. */
    private fun followOnTheWayOut(on: RouteProfile = profile) = Follow(on).apply {
        to(fix(Spot(600.0), course = NORTH, second = 0))
    }

    @Test
    fun aHikerWalkingHomeIsFollowedAlongTheWayBack() {
        val follow = Follow(profile)
        var coverage = TrailWalkCoverage()
        var home = 0.0

        val corners = FollowFixtures.outAndBackCorners(1_000.0, apartMeters = 3.0)
        for (fix in FollowFixtures.walk(corners, stepMeters = 10.0)) {
            val match = follow.to(fix)
            assertThat(match.offRouteMeters).isAtMost(RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS)
            coverage = coverage.withRecordedMatch(match.distanceAlongRouteMeters)
            home = match.distanceAlongRouteMeters
        }

        assertThat(home).isWithin(LAG_METERS).of(profile.totalDistanceMeters)
        assertThat(coverage.fractionComplete(profile.totalDistanceMeters))
            .isAtLeast(TrailWalkPolicy.REACHED_END_FRACTION)
        assertThat(coverage.direction).isEqualTo(TrailWalkDirection.TOWARDS_END)
    }

    @Test
    fun threeContraryFixesInARowMoveTheFollowAndTwoDoNot() {
        val follow = followOnTheWayOut()

        assertThat(follow.to(fix(Spot(590.0), SOUTH, second = 1)).distanceAlongRouteMeters).isLessThan(halfway)
        assertThat(follow.to(fix(Spot(580.0), SOUTH, second = 2)).distanceAlongRouteMeters).isLessThan(halfway)
        assertThat(follow.to(fix(Spot(570.0), SOUTH, second = 3)).distanceAlongRouteMeters).isGreaterThan(halfway)
        // Standing still there says nothing new, so the way back stays.
        assertThat(follow.to(fix(Spot(570.0), course = null, second = 4)).distanceAlongRouteMeters)
            .isGreaterThan(halfway)
    }

    @Test
    fun oneOddCourseOrAShortLookBackLeavesTheHikerOnTheWayOut() {
        val follow = followOnTheWayOut()
        val courses = listOf(SOUTH, NORTH, SOUTH, SOUTH, NORTH, SOUTH, SOUTH, null, NORTH)

        courses.forEachIndexed { index, course ->
            val match = follow.to(fix(Spot(600.0 + index), course, second = index + 1))
            assertThat(match.distanceAlongRouteMeters).isWithin(LAG_METERS).of(600.0 + index)
        }
    }

    @Test
    fun readingOneFixAgainIsNotAnotherContraryFix() {
        val follow = followOnTheWayOut()
        val cached = fix(Spot(590.0), SOUTH, second = 1)

        repeat(5) { assertThat(follow.to(cached).distanceAlongRouteMeters).isLessThan(halfway) }

        assertThat(follow.to(fix(Spot(580.0), SOUTH, second = 2)).distanceAlongRouteMeters).isLessThan(halfway)
        assertThat(follow.to(fix(Spot(570.0), SOUTH, second = 3)).distanceAlongRouteMeters).isGreaterThan(halfway)
    }

    @Test
    fun aFixThatCannotBeUsedOrIsOffTheTrailEndsTheRunOfContraryFixes() {
        val interruptions = mapOf<String, Follow.() -> Unit>(
            "unusable" to { anchor = anchor?.interrupted() },
            "off the trail" to { to(fix(Spot(590.0, east = -200.0), SOUTH, second = 3)) }
        )
        for ((name, interrupt) in interruptions) {
            val follow = followOnTheWayOut()
            follow.to(fix(Spot(599.0), SOUTH, second = 1))
            follow.to(fix(Spot(598.0), SOUTH, second = 2))

            follow.interrupt()

            assertWithMessage(name)
                .that(follow.to(fix(Spot(590.0), SOUTH, second = 4)).distanceAlongRouteMeters)
                .isLessThan(halfway)
        }
    }

    @Test
    fun aCourseCannotReplaceAMatchOnTheTrailWithOneOffIt() {
        val wide = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 1_000.0, apartMeters = 15.0))
        val follow = followOnTheWayOut(on = wide)

        for (second in 1..5) {
            val match = follow.to(fix(Spot(600.0 - second, east = -70.0), SOUTH, second))

            assertThat(match.offRouteMeters).isAtMost(RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS)
            assertThat(match.distanceAlongRouteMeters).isLessThan(wide.totalDistanceMeters / 2.0)
        }
    }

    /**
     * A viewpoint 100 m east of the first kilometer of a trail 3 km out, its legs 5 m apart. Going
     * there the hiker is 76 to 80 m from the way out and 5 m nearer the way back, 4 km along.
     */
    @Test
    fun aViewpointBesideTheWayOutLeavesTheFollowOnIt() {
        val long = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 3_000.0, apartMeters = 5.0))
        val follow = Follow(long)
        val detour = listOf(Spot(900.0), Spot(1_000.0), Spot(1_000.0, 100.0), Spot(1_000.0), Spot(1_200.0))

        val last = FollowFixtures.walk(detour, stepMeters = 2.0).map(follow::to).last()

        assertThat(last.distanceAlongRouteMeters).isWithin(LAG_METERS).of(1_200.0)
    }

    @Test
    fun theFirstCourseSettlesWhereAHikerStandingStillWasPlaced() {
        val follow = Follow(profile)
        // Opened standing still on the way home: placed on the way out, nearest the start.
        assertThat(follow.to(fix(Spot(300.0, 3.0), course = null, second = 0)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(300.0)

        val home = follow.to(fix(Spot(290.0, 3.0), SOUTH, second = 1))

        assertThat(home.distanceAlongRouteMeters).isWithin(LAG_METERS).of(profile.totalDistanceMeters - 290.0)
    }

    /** Further back than the window around the last match reaches, where a run of contrary fixes finds nothing. */
    @Test
    fun aWalkRestoredOnTheWayHomeGoesOnAlongTheWayBack() {
        val long = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 3_000.0))
        val follow = Follow(long, FollowAnchor.restored(1_000.0))

        // Standing still says nothing, so the last match still decides.
        assertThat(follow.to(fix(Spot(990.0), course = null, second = 0)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(990.0)
        assertThat(follow.to(fix(Spot(980.0), SOUTH, second = 1)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(long.totalDistanceMeters - 980.0)
    }

    @Test
    fun aWalkRestoredOnItsSecondLapStaysOnIt() {
        val square = listOf(Spot(0.0), Spot(400.0), Spot(400.0, 400.0), Spot(0.0, 400.0), Spot(0.0))
        val laps = RouteProfile.from(FollowFixtures.line(*(square + square.drop(1)).toTypedArray()))
        val follow = Follow(laps, FollowAnchor.restored(1_800.0))

        assertThat(follow.to(fix(Spot(210.0), NORTH, second = 0)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(1_810.0)
    }

    /** Both ends of the loop are in the window all the way round. */
    @Test
    fun aShortLoopIsFollowedRoundToItsEndEitherWay() {
        val corners = listOf(Spot(0.0), Spot(150.0), Spot(150.0, 150.0), Spot(0.0, 150.0), Spot(0.0))
        val loop = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))

        assertFollows(loop, FollowFixtures.walk(corners, noiseMeters = 4.0)) { it }

        // The other way round starts on the wrong end, where both meet, until the way in is clear of it.
        val reversed = Follow(loop).let { follow -> FollowFixtures.walk(corners.reversed()).map(follow::to) }
        assertThat(reversed.last().distanceAlongRouteMeters).isWithin(LAG_METERS).of(0.0)
        assertThat(reversed.count { it.distanceAlongRouteMeters in 100.0..500.0 }).isAtLeast(50)
    }

    /** Its two passes cross at 60 degrees, so walked backwards the other pass agrees with the course. */
    @Test
    fun aFigureOfEightKeepsToThePassTheHikerIsOnAtItsCrossingEitherWay() {
        val corners = listOf(Spot(0.0), Spot(400.0, 231.0), Spot(400.0), Spot(0.0, 231.0))
        val eight = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))

        assertFollows(eight, FollowFixtures.walk(corners, noiseMeters = 4.0)) { it }
        assertFollows(eight, FollowFixtures.walk(corners.reversed(), noiseMeters = 4.0)) {
            eight.totalDistanceMeters - it
        }
    }

    /**
     * Out along a stem, round a loop of 800 m against the way it is stored, and home along the stem.
     * Round a loop longer than the window the way home is out of the second opinion's reach.
     */
    @Test
    fun aLoopAtTheEndOfAStemWalkedTheOtherWayRoundStillReachesTheEnd() {
        val stem = listOf(Spot(0.0), Spot(600.0))
        val loop = listOf(Spot(600.0, 200.0), Spot(800.0, 200.0), Spot(800.0))
        val lollipop = RouteProfile.from(
            FollowFixtures.line(*(stem + loop + Spot(600.0) + Spot(0.0)).toTypedArray())
        )
        val follow = Follow(lollipop)
        var coverage = TrailWalkCoverage()

        val last = FollowFixtures.walk(stem + loop.reversed() + Spot(600.0) + Spot(0.0)).map { fix ->
            follow.to(fix).also { coverage = coverage.withRecordedMatch(it.distanceAlongRouteMeters) }
        }.last()

        assertThat(last.distanceAlongRouteMeters).isWithin(LAG_METERS).of(lollipop.totalDistanceMeters)
        assertThat(coverage.fractionComplete(lollipop.totalDistanceMeters))
            .isAtLeast(TrailWalkPolicy.REACHED_END_FRACTION)
    }

    /**
     * Walked against the way they are stored, two legs 23 degrees apart look like a way out and a
     * way back while both are within the tie, about 50 m either side of their hairpin. The match may
     * read the neighbor there, and is on the hiker's own leg past it.
     */
    @Test
    fun switchbacksAreFollowedToTheirEndEitherWay() {
        val corners = (0..6).map { bend -> Spot(north = bend * 60.0, east = if (bend % 2 == 0) 0.0 else 300.0) }
        val zigzag = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))

        assertFollows(zigzag, FollowFixtures.walk(corners, noiseMeters = 4.0)) { it }
        assertFollows(
            zigzag,
            FollowFixtures.walk(corners.reversed(), noiseMeters = 4.0),
            toleranceMeters = 2 * 52.0 + LAG_METERS
        ) { zigzag.totalDistanceMeters - it }
    }

    /** Recorded up, stopped at the hut, and resumed 40 m further on for the way down. */
    @Test
    fun theWayBackIsFoundAcrossAPauseAndThePausedLegNeverIs() {
        val up = FollowFixtures.line(Spot(0.0), Spot(1_000.0))
        val down = FollowFixtures.line(Spot(1_000.0, 40.0), Spot(960.0, 3.0), Spot(0.0, 3.0))
        val route = up + down.mapIndexed { index, point ->
            if (index == 0) point.copy(boundary = RouteBoundary.PAUSED) else point
        }
        val paused = RouteProfile.from(route)
        val follow = Follow(paused)
        val walked = listOf(Spot(0.0), Spot(1_000.0), Spot(1_000.0, 40.0), Spot(960.0, 3.0), Spot(0.0, 3.0))

        val matches = FollowFixtures.walk(walked).map(follow::to)

        assertThat(matches.last().distanceAlongRouteMeters).isWithin(LAG_METERS).of(paused.totalDistanceMeters)
        // Halfway across the pause the nearest trail is 20 m away, at either end of it.
        val between = Follow(paused).to(fix(Spot(1_000.0, 20.0), course = null, second = 0))
        assertThat(between.offRouteMeters).isGreaterThan(10.0)
    }

    /** Every fix of [fixes] matches about where the hiker is, walked meters turned into a place by [along]. */
    private fun assertFollows(
        profile: RouteProfile,
        fixes: List<LocationFix>,
        toleranceMeters: Double = FOLLOW_TOLERANCE_METERS,
        along: (Double) -> Double
    ) {
        val follow = Follow(profile)
        fixes.forEachIndexed { index, fix ->
            val walked = profile.totalDistanceMeters * index / fixes.lastIndex
            assertWithMessage("fix $index of ${fixes.lastIndex}")
                .that(follow.to(fix).distanceAlongRouteMeters)
                .isWithin(toleranceMeters).of(along(walked))
        }
    }

    private companion object {
        const val NORTH = 0.0
        const val SOUTH = 180.0
        const val LAG_METERS = FollowFixtures.LAG_METERS

        /** Twice the tie between two legs, for the few fixes round a hairpin. */
        const val FOLLOW_TOLERANCE_METERS = 45.0
    }
}
