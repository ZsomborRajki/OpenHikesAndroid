package app.openhikes.core.model

import app.openhikes.core.model.FollowFixtures.Spot
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class WatchTrailFollowerTest {
    /** A 2 km trail due north, sent as two points, with the hike's own length 10% longer. */
    private val trail = WatchTrail(
        hikeId = "hike",
        title = "Ridge",
        points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.0 + 2_000.0 / METERS_PER_DEGREE, 8.0)),
        pauseIndices = emptyList(),
        junctions = listOf(TrailJunction(1_000.0, JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_RIGHT)),
        lengthMeters = 2_200.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = 0L
    )

    private var now = 1_000_000L

    private fun fixAt(metersNorth: Double, metersEast: Double = 0.0, accuracy: Double = 5.0): LocationFix {
        now += 10_000L
        return LocationFix(
            latitude = 46.0 + metersNorth / METERS_PER_DEGREE,
            longitude = 8.0 + metersEast / (METERS_PER_DEGREE * 0.6947),
            timestampEpochMillis = now,
            horizontalAccuracyMeters = accuracy,
            courseDegrees = 0.0,
            speedMps = 1.4
        )
    }

    private fun WatchTrailFollower.walk(from: Double, to: Double, warnings: Boolean = true): List<JunctionCue> {
        val cues = mutableListOf<JunctionCue>()
        var at = from
        while (at <= to) {
            onFix(fixAt(at), now, warnings)?.let(cues::add)
            at += 10.0
        }
        return cues
    }

    @Test
    fun walkingAlongTheLineReportsWhatIsLeftOnTheHikesScale() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        assertThat(follower.reading.isOnTrail).isNull()
        assertThat(follower.reading.metersLeft).isEqualTo(2_200.0)

        follower.walk(0.0, 500.0)

        assertThat(follower.reading.isOnTrail).isTrue()
        assertThat(follower.reading.metersLeft).isWithin(5.0).of(1_500.0 * 1.1)
        assertThat(follower.reading.coveredFraction).isWithin(0.01).of(0.25)
        assertThat(follower.reading.nextJunction?.maneuver).isEqualTo(JunctionManeuver.TURN_LEFT)
        assertThat(follower.reading.nextJunction!!.metersAhead).isWithin(5.0).of(500.0 * 1.1)
    }

    @Test
    fun thePositionForTheMapIsTheLastGoodFixAndTheTrailsNearestPoint() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        assertThat(follower.position).isNull()

        follower.onFix(fixAt(500.0, metersEast = 120.0), now, junctionWarningsEnabled = true)
        val strayed = checkNotNull(follower.position)
        follower.onFix(fixAt(900.0, accuracy = 500.0), now, junctionWarningsEnabled = true)

        assertThat(follower.reading.isOnTrail).isFalse()
        assertThat(strayed.offTrailMeters).isWithin(2.0).of(120.0)
        assertThat(strayed.nearestOnTrail.longitude).isWithin(1e-6).of(8.0)
        assertThat(strayed.nearestOnTrail.latitude).isWithin(1e-5).of(strayed.coordinate.latitude)
        assertThat(strayed.courseDegrees).isEqualTo(0.0)
        // The second fix was too poor to say anything.
        assertThat(follower.position).isEqualTo(strayed)
    }

    @Test
    fun aJunctionIsWarnedAheadAndAtItOnceEach() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)

        val cues = follower.walk(0.0, 1_100.0)

        assertThat(cues.map { it.isImminent }).containsExactly(false, true).inOrder()
        assertThat(cues.map { it.maneuver }).containsExactly(JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_LEFT)
    }

    /** Far off the line nothing is warned of until the app is opened, which leaves the progress alone. */
    @Test
    fun aParkedJunctionFeedListensAgainOnlyOnceAsked() {
        fun strayed(isAsked: Boolean): Pair<List<JunctionCue>, WatchFollowReading> {
            val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
            follower.walk(0.0, 500.0)
            follower.onFix(fixAt(500.0, metersEast = 1_200.0), now, junctionWarningsEnabled = true)
            if (isAsked) follower.listenForJunctionsAgain()
            return follower.walk(500.0, 1_100.0) to follower.reading
        }

        val (silent, unasked) = strayed(isAsked = false)
        val (cues, asked) = strayed(isAsked = true)

        assertThat(silent).isEmpty()
        assertThat(cues.map { it.isImminent }).containsExactly(false, true).inOrder()
        assertThat(asked).isEqualTo(unasked)
    }

    @Test
    fun withWarningsOffNothingTaps() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)

        assertThat(follower.walk(0.0, 1_100.0, warnings = false)).isEmpty()
    }

    @Test
    fun warningsTurnedOnCloseToAJunctionWarnOfItAtTheNextFix() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        follower.walk(0.0, 900.0, warnings = false)

        val cue = follower.onFix(fixAt(910.0), now, junctionWarningsEnabled = true)

        assertThat(cue?.maneuver).isEqualTo(JunctionManeuver.TURN_LEFT)
        assertThat(cue?.isImminent).isFalse()
    }

    /** The way walked shows within a few steps, as with warnings on: 40 m is too short for the coverage to tell. */
    @Test
    fun walkingBackFromJustPastAJunctionShowsItAheadWithWarningsOff() {
        val further = TrailJunction(1_500.0, JunctionManeuver.SHARP_LEFT, JunctionManeuver.SHARP_RIGHT)
        val follower = WatchTrailFollower(
            trail.copy(junctions = trail.junctions + further),
            startedAtEpochMillis = now
        )

        for (at in 1_050 downTo 1_010 step 10) {
            assertThat(follower.onFix(fixAt(at.toDouble()), now, junctionWarningsEnabled = false)).isNull()
        }

        assertThat(follower.reading.nextJunction?.maneuver).isEqualTo(JunctionManeuver.TURN_RIGHT)
        assertThat(follower.reading.nextJunction!!.metersAhead).isWithin(2.0).of(10.0 * 1.1)
    }

    /** The way walked is followed with warnings off too, so neither the screen nor a later warning is behind it. */
    @Test
    fun turningBackAfterWarningsWentOffShowsAndLaterWarnsOfTheTurnThatWay() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        follower.walk(0.0, 1_400.0)
        for (at in 1_390 downTo 1_130 step 10) {
            follower.onFix(fixAt(at.toDouble()), now, junctionWarningsEnabled = false)
        }

        assertThat(follower.reading.nextJunction?.maneuver).isEqualTo(JunctionManeuver.TURN_RIGHT)
        assertThat(follower.reading.nextJunction!!.metersAhead).isWithin(5.0).of(130.0 * 1.1)

        val cue = follower.onFix(fixAt(1_120.0), now, junctionWarningsEnabled = true)
        assertThat(cue?.maneuver).isEqualTo(JunctionManeuver.TURN_RIGHT)
    }

    @Test
    fun aFixFarOffTheLineIsOffTrailAndShowsNoJunction() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        follower.walk(0.0, 300.0)

        follower.onFix(fixAt(310.0, metersEast = 120.0), now, junctionWarningsEnabled = true)

        assertThat(follower.reading.isOnTrail).isFalse()
        assertThat(follower.reading.nextJunction).isNull()
    }

    @Test
    fun aFixThePhoneWouldRefuseChangesNothing() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        follower.walk(0.0, 300.0)
        val before = follower.reading

        follower.onFix(fixAt(800.0, accuracy = 120.0), now, junctionWarningsEnabled = true)
        val stale = fixAt(900.0)
        follower.onFix(stale, now + 120_000L, junctionWarningsEnabled = true)

        assertThat(follower.reading).isEqualTo(before)
    }

    @Test
    fun walkingTheWholeLineReachesTheEnd() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)

        follower.walk(0.0, 2_000.0)

        assertThat(follower.reading.hasReachedEnd).isTrue()
        assertThat(follower.reading.metersLeft).isEqualTo(0.0)
    }

    /** 1.5 km out and back, with fixes about every 7 m. */
    @Test
    fun walkingOutAndBackReachesTheEnd() {
        for (apart in listOf(0.0, 5.0)) {
            for (noise in listOf(0.0, 4.0)) {
                val corners = FollowFixtures.outAndBackCorners(1_500.0, apart)
                val follower = WatchTrailFollower(outAndBack(corners), startedAtEpochMillis = 0L)

                val leftOnTheWay = FollowFixtures.walk(corners, noiseMeters = noise).map { fix ->
                    follower.onFix(fix, fix.timestampEpochMillis, junctionWarningsEnabled = false)
                    follower.reading.metersLeft
                }

                val trail = "legs $apart m apart, $noise m noise"
                assertWithMessage(trail).that(follower.reading.hasReachedEnd).isTrue()
                assertWithMessage(trail).that(follower.reading.coveredFraction).isAtLeast(0.95)
                // A third of the way home.
                assertWithMessage(trail).that(leftOnTheWay[leftOnTheWay.size * 2 / 3]).isWithin(30.0).of(1_000.0)
            }
        }
    }

    /** Nothing holds the hike clock while the watch only follows: it moves with the watch's own. */
    @Test
    fun aClockChangedOnTheWayOutLeavesTheHikerFollowedHome() {
        for (changedBySeconds in listOf(3_600L, -3_600L)) {
            val corners = FollowFixtures.outAndBackCorners(1_500.0, apartMeters = 0.0)
            val follower = WatchTrailFollower(outAndBack(corners), startedAtEpochMillis = 0L)
            val fixes = FollowFixtures.walk(corners)
            val first = fixes.first().timestampEpochMillis

            fixes.forEachIndexed { index, fix ->
                val changed = if (index > fixes.size / 4) changedBySeconds * 1_000L else 0L
                val delivered = fix.copy(
                    timestampEpochMillis = fix.timestampEpochMillis + changed,
                    elapsedRealtimeMillis = fix.timestampEpochMillis - first
                )
                follower.onFix(delivered, delivered.timestampEpochMillis, junctionWarningsEnabled = false)
            }

            val change = "clock changed by $changedBySeconds s, covered ${follower.reading.coveredFraction}"
            assertWithMessage(change).that(follower.reading.hasReachedEnd).isTrue()
        }
    }

    @Test
    fun aShortLookBackKeepsTheWayOut() {
        val corners = FollowFixtures.outAndBackCorners(1_500.0, apartMeters = 0.0)
        val follower = WatchTrailFollower(outAndBack(corners), startedAtEpochMillis = 0L)
        fun follow(north: Double, course: Double, second: Int) {
            val fix = FollowFixtures.fix(Spot(north), course, second)
            follower.onFix(fix, fix.timestampEpochMillis, junctionWarningsEnabled = false)
        }
        follow(north = 1_100.0, course = 0.0, second = 0)
        follow(north = 1_200.0, course = 0.0, second = 70)

        follow(north = 1_195.0, course = 180.0, second = 75)
        follow(north = 1_190.0, course = 180.0, second = 80)
        follow(north = 1_195.0, course = 0.0, second = 85)
        follow(north = 1_185.0, course = 180.0, second = 90)

        assertThat(follower.reading.metersLeft).isWithin(5.0).of(1_815.0)
    }

    /** Turned round short of the tip: the ground between is never credited, so the trail is not finished. */
    @Test
    fun turningRoundShortOfTheTipNeverFinishesTheTrail() {
        for (shortBy in listOf(90.0, 120.0, 180.0, 240.0)) {
            for (apart in listOf(0.0, 5.0)) {
                for (noise in listOf(0.0, 4.0)) {
                    val turn = 1_500.0 - shortBy
                    val follower = WatchTrailFollower(
                        outAndBack(FollowFixtures.outAndBackCorners(1_500.0, apart)),
                        startedAtEpochMillis = 0L
                    )

                    followed(follower, listOf(Spot(0.0), Spot(turn), Spot(0.0)), noiseMeters = noise)

                    val walk = "turned $shortBy m short, legs $apart m apart, $noise m noise"
                    assertWithMessage(walk).that(follower.reading.coveredFraction).isAtMost(2 * turn / 3_000.0 + 0.01)
                    if (shortBy > 90.0) assertWithMessage(walk).that(follower.reading.hasReachedEnd).isFalse()
                    assertWithMessage(walk).that(follower.reading.metersLeft).isLessThan(30.0)
                }
            }
        }
    }

    /** A turn at the tip, wherever around it the fixes fell. */
    @Test
    fun aTurnAtTheTipFinishesTheTrailWithSparseFixes() {
        for (step in listOf(30.0, 50.0, 90.0)) {
            for (offset in 0 until 10) {
                val from = offset * step / 10.0
                val follower = WatchTrailFollower(
                    outAndBack(FollowFixtures.outAndBackCorners(1_500.0, apartMeters = 0.0)),
                    startedAtEpochMillis = 0L
                )
                var second = 0
                val places = generateSequence(from) { it + step }.takeWhile { it < 3_000.0 } + 3_000.0
                for (walked in places) {
                    val home = walked > 1_500.0
                    val north = if (home) 3_000.0 - walked else walked
                    val fix = FollowFixtures.fix(Spot(north), if (home) 180.0 else 0.0, second)
                    follower.onFix(fix, fix.timestampEpochMillis, junctionWarningsEnabled = false)
                    second += (step / 1.4).toInt()
                }

                assertWithMessage("a fix every $step m from $from m, covered ${follower.reading.coveredFraction}")
                    .that(follower.reading.hasReachedEnd).isTrue()
            }
        }
    }

    /** On a short trail the tip is a large part of the whole, so it has to be credited. */
    @Test
    fun aShortTrailOutAndBackReachesItsEnd() {
        for (turn in listOf(300.0, 500.0)) {
            for (noise in listOf(0.0, 4.0)) {
                val corners = FollowFixtures.outAndBackCorners(turn, apartMeters = 0.0)
                val follower = WatchTrailFollower(
                    outAndBack(corners).copy(lengthMeters = 2 * turn),
                    startedAtEpochMillis = 0L
                )

                followed(follower, corners, noiseMeters = noise)

                assertWithMessage("$turn m out, $noise m noise, covered ${follower.reading.coveredFraction}")
                    .that(follower.reading.hasReachedEnd).isTrue()
            }
        }
    }

    /** Its two ends meet at the trailhead, where a walk the other way round is first read at the wrong one. */
    @Test
    fun aShortLoopReachesItsEndEitherWayRound() {
        for (side in listOf(250.0, 500.0)) {
            for (noise in listOf(0.0, 4.0)) {
                val corners = listOf(Spot(0.0), Spot(side), Spot(side, side), Spot(0.0, side), Spot(0.0))
                for (walked in listOf(corners, corners.reversed())) {
                    val follower = WatchTrailFollower(
                        outAndBack(corners).copy(lengthMeters = 4 * side),
                        startedAtEpochMillis = 0L
                    )

                    followed(follower, walked, noiseMeters = noise)

                    val loop = "sides of $side m, $noise m noise, covered ${follower.reading.coveredFraction}"
                    assertWithMessage(loop).that(follower.reading.hasReachedEnd).isTrue()
                }
            }
        }
    }

    /**
     * Its last stretch leaves the trailhead 60 degrees from its first, so the hiker is well along it before
     * the first is out of reach. On 1.2 km the trail's end is just outside the window round its start, too.
     */
    @Test
    fun aThreeCorneredLoopReachesItsEndEitherWayRound() {
        for (meters in listOf(700.0, 1_050.0, 1_200.0, 2_000.0)) {
            val side = meters / 3.0
            val corners = listOf(Spot(0.0), Spot(0.866 * side, -side / 2), Spot(0.866 * side, side / 2), Spot(0.0))
            for (walked in listOf(corners, corners.reversed())) {
                for (seconds in listOf(1, 3, 10)) {
                    val follower = WatchTrailFollower(drawn(corners, meters), startedAtEpochMillis = 0L)

                    FollowFixtures.walk(walked, stepMeters = 1.3 * seconds, noiseMeters = 3.0, secondsApart = seconds)
                        .forEach { follower.onFix(it, it.timestampEpochMillis, junctionWarningsEnabled = false) }

                    val loop = "$meters m, a fix every $seconds s, covered ${follower.reading.coveredFraction}"
                    assertWithMessage(loop).that(follower.reading.hasReachedEnd).isTrue()
                }
            }
        }
    }

    /** The match that finds the hiker on the last stretch lies far ahead along the line: no step that way. */
    @Test
    fun theFirstJunctionOfALoopWalkedTheOtherWayRoundIsWarnedOfForThatWay() {
        val corners = listOf(Spot(0.0), Spot(400.0), Spot(400.0, 400.0), Spot(0.0, 400.0), Spot(0.0))
        val junctions = (1_400..1_560 step 40).map {
            TrailJunction(
                it.toDouble(),
                towardsEnd = JunctionManeuver.TURN_LEFT,
                towardsStart = JunctionManeuver.TURN_RIGHT
            )
        }
        // Some meters the stored way first, before the hiker makes up their mind.
        val straightAway = corners.reversed()
        for (walked in listOf(straightAway, listOf(Spot(0.0), Spot(30.0)) + straightAway)) {
            val follower = WatchTrailFollower(
                drawn(corners, meters = 1_600.0).copy(junctions = junctions),
                startedAtEpochMillis = 0L
            )

            val cues = FollowFixtures.walk(walked, stepMeters = 1.3, secondsApart = 1).mapNotNull {
                follower.onFix(it, it.timestampEpochMillis, junctionWarningsEnabled = true)
            }

            assertThat(cues).isNotEmpty()
            assertThat(cues.map { it.maneuver }.toSet()).containsExactly(JunctionManeuver.TURN_RIGHT)
        }
    }

    /** Down switchbacks stored the way up, where the legs beside the hiker's run the way they walk. */
    @Test
    fun switchbacksWalkedTheOtherWayWarnOfEachJunctionOnceForThatWay() {
        val zigzag = (0..6).map { bend -> Spot(north = bend * 70.0, east = if (bend % 2 == 0) 0.0 else 300.0) }
        val trails = listOf(
            zigzag,
            FollowFixtures.switchbackCorners(legMeters = 100.0, apartMeters = 25.0),
            FollowFixtures.switchbackCorners(legMeters = 200.0, apartMeters = 25.0)
        )
        for (corners in trails) {
            val meters = RouteProfile.from(FollowFixtures.line(*corners.toTypedArray())).totalDistanceMeters
            val junctions = listOf(-250.0, 0.0, 250.0).map {
                TrailJunction(
                    meters / 2.0 + it,
                    towardsEnd = JunctionManeuver.TURN_LEFT,
                    towardsStart = JunctionManeuver.KEEP_RIGHT
                )
            }
            val switchbacks = outAndBack(corners).copy(lengthMeters = meters, junctions = junctions)
            for ((walked, maneuver) in listOf(
                corners to JunctionManeuver.TURN_LEFT,
                corners.reversed() to JunctionManeuver.KEEP_RIGHT
            )) {
                val follower = WatchTrailFollower(switchbacks, startedAtEpochMillis = 0L)
                val cues = FollowFixtures.walk(walked, noiseMeters = 3.0).mapNotNull {
                    follower.onFix(it, it.timestampEpochMillis, junctionWarningsEnabled = true)
                }

                val walk = "$meters m, $maneuver"
                assertWithMessage(walk).that(cues.map { it.maneuver }.toSet()).containsExactly(maneuver)
                assertWithMessage(walk).that(cues.filter { it.isImminent }.map { it.junctionIndex })
                    .containsExactly(0, 1, 2)
                assertWithMessage(walk).that(cues.filterNot { it.isImminent }.map { it.junctionIndex })
                    .containsExactly(0, 1, 2)
            }
        }
    }

    private fun followed(follower: WatchTrailFollower, corners: List<Spot>, noiseMeters: Double) =
        FollowFixtures.walk(corners, noiseMeters = noiseMeters).forEach { fix ->
            follower.onFix(fix, fix.timestampEpochMillis, junctionWarningsEnabled = false)
        }

    /** The trail through [corners] with a point every 10 m, as a recorded one has them. */
    private fun drawn(corners: List<Spot>, meters: Double): WatchTrail = trail.copy(
        points = FollowFixtures.line(*corners.toTypedArray()).map { GeoCoordinate(it.latitude, it.longitude) },
        junctions = emptyList(),
        lengthMeters = meters
    )

    private fun outAndBack(corners: List<Spot>): WatchTrail = trail.copy(
        points = corners.map(FollowFixtures::coordinate),
        junctions = emptyList(),
        lengthMeters = 3_000.0
    )

    @Test
    fun aPausedLegIsNeverTrail() {
        val paused = trail.copy(
            points = listOf(
                GeoCoordinate(46.0, 8.0),
                GeoCoordinate(46.0 + 500.0 / METERS_PER_DEGREE, 8.0),
                GeoCoordinate(46.0 + 1_500.0 / METERS_PER_DEGREE, 8.0),
                GeoCoordinate(46.0 + 2_000.0 / METERS_PER_DEGREE, 8.0)
            ),
            pauseIndices = listOf(2),
            junctions = emptyList()
        )
        val follower = WatchTrailFollower(paused, startedAtEpochMillis = now)

        follower.onFix(fixAt(1_000.0), now, junctionWarningsEnabled = true)

        assertThat(follower.reading.isOnTrail).isFalse()
        assertThat(follower.profile.totalDistanceMeters).isWithin(1.0).of(1_000.0)
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_195.08
    }
}
