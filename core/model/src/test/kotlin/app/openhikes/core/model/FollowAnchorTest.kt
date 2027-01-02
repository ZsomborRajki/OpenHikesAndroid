package app.openhikes.core.model

import app.openhikes.core.model.FollowFixtures.Spot
import app.openhikes.core.model.FollowFixtures.fix
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Test

/** iOS's `OutAndBackFollowTests`, and the trails the same rule must leave alone. */
class FollowAnchorTest {
    /** A kilometer north, then back along the same path, the way back 3 m to the east. */
    private val profile = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 1_000.0, apartMeters = 3.0))
    private val halfway = profile.totalDistanceMeters / 2.0

    private class Follow(private val profile: RouteProfile, var anchor: FollowAnchor? = null) {
        /** What a walk following these matches has covered. */
        var coverage = TrailWalkCoverage()
            private set

        fun to(fix: LocationFix): RouteProjection {
            val step = FollowAnchor.advance(anchor, profile, fix)
            val match = checkNotNull(step.match)
            anchor = step.anchor
            coverage = if (match.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS) {
                coverage.withFollowed(step, fix.horizontalAccuracyMeters)
            } else {
                coverage.withBrokenContinuity()
            }
            return match
        }
    }

    /** On the way out, 600 m along, with a course that has settled it. */
    private fun followOnTheWayOut(on: RouteProfile = profile) = Follow(on).apply {
        to(fix(Spot(600.0), course = NORTH, second = 0))
    }

    @Test
    fun aHikerWalkingHomeIsFollowedAlongTheWayBack() {
        val follow = Follow(profile)
        var home = 0.0

        val corners = FollowFixtures.outAndBackCorners(1_000.0, apartMeters = 3.0)
        for (fix in FollowFixtures.walk(corners, stepMeters = 10.0)) {
            val match = follow.to(fix)
            assertThat(match.offRouteMeters).isAtMost(RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS)
            home = match.distanceAlongRouteMeters
        }

        assertThat(home).isWithin(LAG_METERS).of(profile.totalDistanceMeters)
        assertThat(follow.coverage.fractionComplete(profile.totalDistanceMeters))
            .isAtLeast(TrailWalkPolicy.REACHED_END_FRACTION)
        assertThat(follow.coverage.direction).isEqualTo(TrailWalkDirection.TOWARDS_END)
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

    /** The watch's follow does not hold the hike clock, so the times of two fixes can be on two clocks. */
    @Test
    fun aClockChangedBetweenTwoFixesNeitherHidesAJumpNorMakesOne() {
        val straight = RouteProfile.from(FollowFixtures.line(Spot(0.0), Spot(3_000.0)))
        for (changedBySeconds in listOf(0, 3_600, -3_600, 590, -590)) {
            fun leftLegAfter(seconds: Int): Double? {
                val before = fix(Spot(600.0), course = NORTH, second = 0).copy(elapsedRealtimeMillis = 1_000L)
                val after = fix(Spot(1_400.0), course = NORTH, second = seconds + changedBySeconds)
                    .copy(elapsedRealtimeMillis = 1_000L + seconds * 1_000L)
                val anchor = FollowAnchor.advance(null, straight, before).anchor
                return FollowAnchor.advance(anchor, straight, after).leftLegAtMeters
            }

            val change = "clock changed by $changedBySeconds s"
            assertWithMessage("800 m in 5 s, $change").that(leftLegAfter(seconds = 5)).isNotNull()
            assertWithMessage("800 m in 10 min, $change").that(leftLegAfter(seconds = 600)).isNull()
        }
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
    fun threeCoursesSettleWhereAHikerStandingStillWasPlaced() {
        val follow = Follow(profile)
        // Opened standing still on the way home: placed on the way out, nearest the start.
        assertThat(follow.to(fix(Spot(300.0, 3.0), course = null, second = 0)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(300.0)

        val home = (1..3).map { follow.to(fix(Spot(300.0 - it * 7, 3.0), SOUTH, second = it)) }

        assertThat(home.last().distanceAlongRouteMeters).isWithin(LAG_METERS).of(profile.totalDistanceMeters - 279.0)
    }

    /** Further back than the window around the last match reaches, where a run of contrary fixes finds nothing. */
    @Test
    fun aWalkRestoredOnTheWayHomeGoesOnAlongTheWayBack() {
        val long = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 3_000.0))
        val follow = Follow(long, FollowAnchor.restored(1_000.0))

        // Standing still says nothing, so the last match still decides.
        assertThat(follow.to(fix(Spot(990.0), course = null, second = 0)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(990.0)
        val home = (1..3).map { follow.to(fix(Spot(990.0 - it * 7), SOUTH, second = it)) }

        assertThat(home.last().distanceAlongRouteMeters).isWithin(LAG_METERS).of(long.totalDistanceMeters - 969.0)
    }

    @Test
    fun aWalkRestoredOnItsSecondLapStaysOnIt() {
        val square = listOf(Spot(0.0), Spot(400.0), Spot(400.0, 400.0), Spot(0.0, 400.0), Spot(0.0))
        val laps = RouteProfile.from(FollowFixtures.line(*(square + square.drop(1)).toTypedArray()))
        val follow = Follow(laps, FollowAnchor.restored(1_800.0))

        assertThat(follow.to(fix(Spot(210.0), NORTH, second = 0)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(1_810.0)
    }

    @Test
    fun oneBadBearingAfterARelaunchLeavesTheWalkOnItsLeg() {
        val long = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 1_500.0))
        val follow = Follow(long, FollowAnchor.restored(600.0))

        assertThat(follow.to(fix(Spot(605.0), SOUTH, second = 0)).distanceAlongRouteMeters)
            .isWithin(LAG_METERS).of(605.0)
        for (step in 1..20) {
            assertThat(follow.to(fix(Spot(605.0 + step * 7), NORTH, second = step * 5)).distanceAlongRouteMeters)
                .isWithin(LAG_METERS).of(605.0 + step * 7)
        }
    }

    /** One bad bearing may start a follow on the way back; the ones after it put that right. */
    @Test
    fun oneBadBearingAtTheStartOfAFollowIsPutRight() {
        val long = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 1_500.0))
        val follow = Follow(long)
        follow.to(fix(Spot(600.0), SOUTH, second = 0))

        val matches = (1..5).map { follow.to(fix(Spot(600.0 + it * 7), NORTH, second = it * 5)) }

        assertThat(matches.last().distanceAlongRouteMeters).isWithin(LAG_METERS).of(635.0)
    }

    /** Off to a viewpoint southeast of the way out, across the way back 5 m beside it, and on north again. */
    @Test
    fun aDiagonalDetourLeavesTheFollowOnTheWayOut() {
        val long = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 1_500.0, apartMeters = 5.0))
        for (bearing in listOf(100.0, 120.0, 130.0)) {
            val away = Math.toRadians(bearing)
            val view = Spot(1_100.0 + 60.0 * cos(away), 60.0 * sin(away))
            val follow = Follow(long)

            val detour = listOf(Spot(900.0), Spot(1_100.0), view, Spot(1_100.0), Spot(1_300.0))
            val matches = FollowFixtures.walk(detour, stepMeters = 10.0).map(follow::to)

            assertWithMessage("bearing $bearing").that(matches.maxOf { it.distanceAlongRouteMeters })
                .isLessThan(1_310.0)
        }
    }

    /**
     * A viewpoint 80 m east of a trail whose way back is 5 m nearer: out there only the way back is
     * in reach. The follow is on the way out again once the hiker walks on, and the tip in between,
     * 200 m off, was never walked.
     */
    @Test
    fun aViewpointOnlyTheWayBackReachesCoversNothingOfTheTip() {
        val long = RouteProfile.from(FollowFixtures.outAndBack(turnMeters = 1_500.0, apartMeters = 5.0))
        val follow = Follow(long)
        val detour = listOf(Spot(0.0), Spot(1_300.0), Spot(1_300.0, 79.0), Spot(1_300.0), Spot(1_400.0))

        val matches = FollowFixtures.walk(detour, stepMeters = 2.0).map(follow::to)

        assertThat(matches.maxOf { it.distanceAlongRouteMeters }).isGreaterThan(1_600.0)
        assertThat(matches.last().distanceAlongRouteMeters).isWithin(LAG_METERS).of(1_400.0)
        assertThat(follow.coverage.coveredMeters).isAtMost(1_450.0)
    }

    /** A line recorded with GPS: each of its points up to 4 m off, and so are the fixes and their courses. */
    @Test
    fun anUnevenlyDrawnOutAndBackIsFollowedHome() {
        for (seed in 1..20) {
            val random = Random(seed)
            fun off(by: Double) = random.nextDouble(-by, by)
            val corners = FollowFixtures.outAndBackCorners(1_000.0, apartMeters = 0.0)
            val uneven = RouteProfile.from(
                FollowFixtures.outAndBack(turnMeters = 1_000.0).map {
                    it.copy(
                        latitude = it.latitude + off(4.0) / 111_320.0,
                        longitude =
                        it.longitude + off(4.0) / 75_900.0
                    )
                }
            )
            val follow = Follow(uneven)
            var switched = 0
            var before = 0.0

            for (fix in FollowFixtures.walk(corners, noiseMeters = 4.0)) {
                val course = ((fix.courseDegrees ?: 0.0) + off(25.0) + 360.0) % 360.0
                val match = follow.to(fix.copy(courseDegrees = course))
                if (abs(match.distanceAlongRouteMeters - before) > 60.0) switched++
                before = match.distanceAlongRouteMeters
            }

            val walk = "seed $seed, $switched jumps, covered ${follow.coverage.fractionComplete(
                uneven.totalDistanceMeters
            )}"
            assertWithMessage(walk).that(before).isWithin(60.0).of(uneven.totalDistanceMeters)
            assertWithMessage(walk).that(follow.coverage.fractionComplete(uneven.totalDistanceMeters)).isAtLeast(0.95)
        }
    }

    /**
     * A trail whose two ways drift up to some 20 m apart, as a phone in a pocket records them, walked out
     * along the one stored as the way home. Here and there the other is out of reach for a few fixes, and
     * that does not yet make the hiker one who walks against the trail.
     */
    @Test
    fun anOutAndBackWhoseWaysDriftApartIsFollowedHome() {
        for (seed in listOf(11L, 23L, 27L)) {
            val random = java.util.Random(seed)
            var drift = Spot(0.0)
            fun drifting(north: Double): Spot {
                drift = Spot(
                    north = 0.8 * drift.north + 4.8 * random.nextGaussian(),
                    east = 0.8 * drift.east + 4.8 * random.nextGaussian()
                )
                return Spot(north + drift.north, drift.east)
            }
            val out = (0..150).map { it * 10.0 }
            val corners = (out + out.reversed().drop(1)).map(::drifting)
            val trail = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))
            val follow = Follow(trail)

            FollowFixtures.walk(corners.reversed(), stepMeters = 5.0).map(follow::to)

            assertWithMessage("seed $seed").that(follow.coverage.fractionComplete(trail.totalDistanceMeters))
                .isAtLeast(TrailWalkPolicy.REACHED_END_FRACTION)
        }
    }

    /**
     * Joined halfway and left there again, past a trailhead where the trail's first leg runs across its last.
     * Half of it is walked when the hiker passes the trailhead, and no more.
     */
    @Test
    fun aLoopWalkedFromHalfwayPastItsCornerIsHalfWalked() {
        val corners = listOf(Spot(0.0), Spot(250.0), Spot(250.0, 250.0), Spot(0.0, 250.0), Spot(0.0))
        val loop = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))
        for (stepMeters in listOf(1.3, 4.0, 7.0)) {
            for (walked in listOf(corners.drop(2) + Spot(60.0), corners.take(3).reversed() + Spot(0.0, 60.0))) {
                val follow = Follow(loop)

                FollowFixtures.walk(walked, stepMeters, secondsApart = (stepMeters / 1.3).toInt()).forEach(follow::to)

                assertWithMessage("a fix every $stepMeters m")
                    .that(follow.coverage.fractionComplete(loop.totalDistanceMeters)).isWithin(0.08).of(0.56)
            }
        }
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

        val last = FollowFixtures.walk(stem + loop.reversed() + Spot(600.0) + Spot(0.0)).map(follow::to).last()

        assertThat(last.distanceAlongRouteMeters).isWithin(LAG_METERS).of(lollipop.totalDistanceMeters)
        assertThat(follow.coverage.fractionComplete(lollipop.totalDistanceMeters))
            .isAtLeast(TrailWalkPolicy.REACHED_END_FRACTION)
    }

    /** Against the way they are stored the leg beside the hiker's runs the way of their course, and theirs does not. */
    @Test
    fun switchbacksAreFollowedToTheirEndEitherWay() {
        val zigzag = (0..6).map { bend -> Spot(north = bend * 60.0, east = if (bend % 2 == 0) 0.0 else 300.0) }
        val trails = mapOf(
            "a zigzag" to zigzag,
            "25 m apart" to FollowFixtures.switchbackCorners(legMeters = 100.0, apartMeters = 25.0),
            "long, 25 m apart" to FollowFixtures.switchbackCorners(legMeters = 200.0, apartMeters = 25.0),
            "15 m apart" to FollowFixtures.switchbackCorners(legMeters = 200.0, apartMeters = 15.0)
        )
        for ((name, corners) in trails) {
            val trail = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))
            val noise = if (name == "15 m apart") 0.0 else 3.0

            assertFollows(trail, FollowFixtures.walk(corners, noiseMeters = noise), name) { it }
            assertFollows(trail, FollowFixtures.walk(corners.reversed(), noiseMeters = noise), "$name, down") {
                trail.totalDistanceMeters - it
            }
        }
    }

    /**
     * With a fix a second and the hiker read some meters beside the line, more than three fixes past a
     * hairpin match the leg just walked, with a course against it. The hiker still goes on down.
     */
    @Test
    fun aFixASecondDoesNotTurnTheHikerRoundAtAHairpin() {
        for (apartMeters in listOf(25.0, 30.0)) {
            val corners = FollowFixtures.switchbackCorners(legMeters = 200.0, apartMeters)
            val trail = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))
            val walked = corners.reversed().map { Spot(it.north + 6.0, it.east + 6.0) }
            val random = Random(seed = 7)
            val fixes = FollowFixtures.walk(walked, stepMeters = 1.3, secondsApart = 1).map {
                val course = checkNotNull(it.courseDegrees) + random.nextDouble(-25.0, 25.0)
                it.copy(courseDegrees = (course + 360.0) % 360.0)
            }
            val follow = Follow(trail)

            fixes.forEachIndexed { index, fix ->
                // The leg beside theirs is some 430 m along the trail from here.
                assertWithMessage("$apartMeters m apart, fix $index").that(follow.to(fix).distanceAlongRouteMeters)
                    .isWithin(100.0).of(trail.totalDistanceMeters * (1.0 - index.toDouble() / fixes.lastIndex))
            }
        }
    }

    /** Twelve fixes a second apart are 15 m, too little to say that the way home is not beside the hiker. */
    @Test
    fun aFewMetersOutOfReachOfTheWayBackDoNotSettleAWalkAgainstTheTrail() {
        val straight = RouteProfile.from(FollowFixtures.line(Spot(0.0), Spot(1_000.0)))
        val follow = Follow(straight)
        (0..10).forEach { follow.to(fix(Spot(500.0 + it), NORTH, second = it)) }

        (1..20).forEach { follow.to(fix(Spot(510.0 - it), SOUTH, second = 10 + it)) }
        assertThat(follow.anchor?.walksAgainst).isFalse()

        (21..60).forEach { follow.to(fix(Spot(510.0 - it), SOUTH, second = 10 + it)) }
        assertThat(follow.anchor?.walksAgainst).isTrue()

        // And round again.
        (1..60).forEach { follow.to(fix(Spot(450.0 + it), NORTH, second = 70 + it)) }
        assertThat(follow.anchor?.walksAgainst).isFalse()
    }

    /** Just turned, the leg beside theirs may be the way back; further down the hiker is on their own. */
    @Test
    fun aHikerWhoTurnsBackOnSwitchbacksIsFollowedDownToTheStart() {
        val corners = FollowFixtures.switchbackCorners(legMeters = 200.0, apartMeters = 25.0)
        val trail = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))
        // Halfway along the sixth leg.
        val up = corners.take(11) + Spot(725.0, 100.0)
        val follow = Follow(trail)

        val matches = FollowFixtures.walk(up + up.reversed().drop(1), noiseMeters = 3.0).map(follow::to)
        val down = matches.drop(matches.size / 2)

        down.forEachIndexed { index, match ->
            val left = 1_825.0 * (down.lastIndex - index) / down.lastIndex
            if (left < 1_400.0) {
                assertWithMessage("$left m before the start").that(match.distanceAlongRouteMeters)
                    .isWithin(FOLLOW_TOLERANCE_METERS).of(left)
            }
        }
    }

    /** Going on along the way down they were on, not along the leg beside it. */
    @Test
    fun aWalkRestoredOnItsWayDownSwitchbacksStaysOnItsLeg() {
        val corners = FollowFixtures.switchbackCorners(legMeters = 200.0, apartMeters = 15.0)
        val trail = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray()))
        // The second leg, 15 m past the first, is walked from its west end to its east end.
        val along = 600.0 + 200.0 + 15.0
        val follow = Follow(trail, FollowAnchor.restored(along + 150.0, TrailWalkDirection.TOWARDS_START))

        for (step in 0..14) {
            val match = follow.to(fix(Spot(615.0, 50.0 + step * 7.0), course = 90.0, second = step * 5))
            assertWithMessage("fix $step").that(match.distanceAlongRouteMeters)
                .isWithin(LAG_METERS).of(along + 150.0 - step * 7.0)
        }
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
        walk: String = "walked",
        along: (Double) -> Double
    ) {
        val follow = Follow(profile)
        fixes.forEachIndexed { index, fix ->
            val walked = profile.totalDistanceMeters * index / fixes.lastIndex
            assertWithMessage("$walk, fix $index of ${fixes.lastIndex}")
                .that(follow.to(fix).distanceAlongRouteMeters)
                .isWithin(FOLLOW_TOLERANCE_METERS).of(along(walked))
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
