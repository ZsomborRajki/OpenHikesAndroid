package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import org.junit.Test

class TrailJunctionFinderTest {
    @Test
    fun warnsToKeepRightWhenTheRouteGoesStraightThroughAYFork() {
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), FORK)
            way(2, FORK, at(0, 300), at(0, 400))
            way(3, FORK, at(-60, 300))
        }.build()

        val junctions = TrailJunctionFinder.junctions(northbound(), graph)

        assertThat(junctions).hasSize(1)
        assertThat(junctions.single().distanceMeters).isWithin(1.0).of(200.0)
        assertThat(junctions.single().towardsEnd).isEqualTo(JunctionManeuver.KEEP_RIGHT)
        // Walking back south the branch leaves wide behind the hiker: straight on needs no word.
        assertThat(junctions.single().towardsStart).isNull()
    }

    @Test
    fun saysNothingAtABendOrSwitchbackWithNoOtherPath() {
        val route = profile(at(0, 0), at(0, 100), at(0, 200), at(100, 200), at(200, 200))
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), at(0, 200), at(100, 200), at(200, 200))
        }.build()
        val switchback = profile(at(0, 0), at(0, 150), at(20, 160), at(10, 10))
        val switchbackGraph = TestGraph().apply {
            way(1, at(0, 0), at(0, 150), at(20, 160), at(10, 10))
        }.build()

        assertThat(TrailJunctionFinder.junctions(route, graph)).isEmpty()
        assertThat(TrailJunctionFinder.junctions(switchback, switchbackGraph)).isEmpty()
        // The geometry-only detector the walk used before announced this bend as a junction.
        assertThat(RouteTurnJunctionDetector.detect(route)).isNotEmpty()
    }

    @Test
    fun ignoresRoadCrossingsBridgesTagSplitsAndDuplicateWays() {
        val graph = TestGraph().apply {
            // Trail split where its surface changes, at the node a road crosses it.
            way(1, at(0, 0), at(0, 100), FORK)
            way(2, FORK, at(0, 300), at(0, 400))
            way(3, at(-100, 200), FORK, at(100, 200), highway = "residential")
            // A footbridge over the trail at 300 m shares no node with it.
            way(4, at(-100, 300.5), at(100, 300.5))
            // The trail's second half drawn again over its own nodes, and with nodes of its own.
            way(5, FORK, at(0, 300), at(0, 400))
            way(6, FORK, at(0, 300.2, id = 900), at(0, 400.2, id = 901))
        }.build()

        assertThat(TrailJunctionFinder.junctions(northbound(), graph)).isEmpty()
    }

    @Test
    fun saysNothingWhereTheRouteGoesStraightOverACrossing() {
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), FORK, at(0, 300), at(0, 400))
            way(2, at(-150, 200), FORK, at(150, 200))
        }.build()

        assertThat(TrailJunctionFinder.junctions(northbound(), graph)).isEmpty()
    }

    @Test
    fun namesTheTurnBothWaysAtATJunction() {
        val route = profile(at(0, 0), at(0, 100), at(0, 200), at(100, 200), at(200, 200))
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), FORK, at(0, 300))
            way(2, FORK, at(100, 200), at(200, 200))
        }.build()

        val junction = TrailJunctionFinder.junctions(route, graph).single()

        assertThat(junction.towardsEnd).isEqualTo(JunctionManeuver.TURN_RIGHT)
        assertThat(junction.towardsStart).isEqualTo(JunctionManeuver.TURN_LEFT)
    }

    @Test
    fun skipsForksAtAPauseOrGpxBreakAndAtTheRouteEnds() {
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), FORK)
            way(2, FORK, at(0, 300), at(0, 400))
            way(3, FORK, at(-60, 300))
        }.build()
        val brokenAtFork = profile(
            at(0, 0),
            at(0, 100),
            at(0, 200),
            at(0, 220, boundary = RouteBoundary.PAUSED),
            at(0, 300),
            at(0, 400)
        )
        val startsAtFork = profile(at(0, 200), at(0, 300), at(0, 400))
        val endsAtFork = profile(at(0, 0), at(0, 100), at(0, 200))

        assertThat(TrailJunctionFinder.junctions(brokenAtFork, graph)).isEmpty()
        assertThat(TrailJunctionFinder.junctions(startsAtFork, graph)).isEmpty()
        assertThat(TrailJunctionFinder.junctions(endsAtFork, graph)).isEmpty()
    }

    @Test
    fun warnsAtAForkEachTimeAnOutAndBackPassesIt() {
        val route = profile(at(0, 0), at(0, 100), at(0, 200), at(0, 400), at(3, 300), at(3, 100), at(3, 0))
        val graph = TestGraph().apply {
            way(1, at(0, 0), FORK_LOW, at(0, 400))
            way(2, FORK_LOW, at(-60, 200))
        }.build()

        val junctions = TrailJunctionFinder.junctions(route, graph)

        assertThat(junctions.map { it.distanceMeters }).hasSize(2)
        assertThat(junctions[0].distanceMeters).isWithin(1.0).of(100.0)
        assertThat(junctions[0].towardsEnd).isEqualTo(JunctionManeuver.KEEP_RIGHT)
        assertThat(junctions[1].distanceMeters).isWithin(1.0).of(700.0)
        assertThat(junctions[1].towardsEnd).isNull()
        assertThat(junctions[1].towardsStart).isEqualTo(JunctionManeuver.KEEP_RIGHT)
        assertThat(TrailForks.passDistances(route, graph)).hasSize(2)
    }

    @Test
    fun replayedFixesWarnGoingOutAndStayQuietComingBack() {
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), FORK, at(0, 400))
            way(2, FORK, at(-60, 300))
            way(3, at(0, 400), at(0, 500), FORK_HIGH, at(0, 700), at(0, 800))
            way(4, FORK_HIGH, at(100, 700))
        }.build()
        val route = profile(at(0, 0), at(0, 200), at(0, 400), at(0, 600), at(0, 800))
        val junctions = TrailJunctionFinder.junctions(route, graph)
        assertThat(junctions).hasSize(2)

        val forward = JunctionAnnouncer(junctions)
        val forwardCues = (0..800 step 10).mapNotNull { forward.advance(it.toDouble(), isOnTrail = true) }
        assertThat(forwardCues.map { it.junctionIndex to it.isImminent }).containsExactly(
            0 to false,
            0 to true,
            1 to false,
            1 to true
        ).inOrder()
        assertThat(forwardCues.map { it.maneuver }.distinct())
            .containsExactly(JunctionManeuver.KEEP_RIGHT, JunctionManeuver.KEEP_LEFT)
            .inOrder()

        val backward = JunctionAnnouncer(junctions)
        val backwardCues = (800 downTo 0 step 10).mapNotNull { backward.advance(it.toDouble(), isOnTrail = true) }
        assertThat(backwardCues).isEmpty()
    }

    @Test
    fun keepsEarlierJunctionsOnlyWhenTheNewReadIsPartial() {
        val early = TrailJunction(200.0, JunctionManeuver.KEEP_LEFT, null)
        val found = listOf(TrailJunction(600.3, JunctionManeuver.TURN_LEFT, null))
        val refound = TrailJunction(200.4, JunctionManeuver.KEEP_LEFT, null)

        assertThat(TrailJunctionFinder.keepingEarlier(found, listOf(early), isPartial = true))
            .containsExactly(early, found.single())
            .inOrder()
        assertThat(TrailJunctionFinder.keepingEarlier(found, listOf(early), isPartial = false))
            .containsExactly(found.single())
        assertThat(TrailJunctionFinder.keepingEarlier(listOf(refound), listOf(early), isPartial = true))
            .containsExactly(refound)
        val elsewhere = listOf(500.0..900.0)
        assertThat(TrailJunctionFinder.keepingEarlier(found, listOf(early), isPartial = true, uncovered = elsewhere))
            .containsExactly(found.single())
        val there = listOf(100.0..300.0)
        assertThat(TrailJunctionFinder.keepingEarlier(found, listOf(early), isPartial = true, uncovered = there))
            .containsExactly(early, found.single())
            .inOrder()
    }

    @Test
    fun readCoverageTellsAMissingGraphFromATrailWithoutForks() {
        val kept = listOf(TrailJunction(200.0, JunctionManeuver.KEEP_LEFT, null))

        assertThat(TrailJunctionRead(emptyList()).coverage).isEqualTo(TrailJunctionCoverage.COMPLETE)
        assertThat(TrailJunctionRead(emptyList(), isPartial = true).coverage)
            .isEqualTo(TrailJunctionCoverage.PARTIAL)
        assertThat(TrailJunctionRead(emptyList(), isPartial = true, hasGraph = false).coverage)
            .isEqualTo(TrailJunctionCoverage.NONE)
        // Junctions kept from an earlier read still guide where the graph is gone.
        assertThat(TrailJunctionRead(kept, isPartial = true, hasGraph = false).coverage)
            .isEqualTo(TrailJunctionCoverage.PARTIAL)
    }

    @Test
    fun corridorRunsSkipPausesAndLegsTooLongToSearch() {
        val route = profile(
            at(0, 0),
            at(0, 100),
            at(0, 200, boundary = RouteBoundary.PAUSED),
            at(0, 300),
            at(0, 400),
            at(40_000, 40_000),
            at(40_000, 40_100)
        )

        val runs = TrailJunctionFinder.corridorRuns(route)

        assertThat(runs.map { it.size }).containsExactly(2, 3, 2).inOrder()
    }

    @Test
    fun maneuverDistinguishesKeepingSidesFromGoingStraight() {
        assertThat(TrailJunctionFinder.maneuver(0.0, 0.0, listOf(90.0, 270.0))).isNull()
        assertThat(TrailJunctionFinder.maneuver(0.0, 330.0, listOf(20.0))).isEqualTo(JunctionManeuver.KEEP_LEFT)
        assertThat(TrailJunctionFinder.maneuver(0.0, 0.0, listOf(330.0, 30.0))).isEqualTo(JunctionManeuver.STRAIGHT)
        assertThat(TrailJunctionFinder.maneuver(0.0, 270.0, listOf(0.0))).isEqualTo(JunctionManeuver.TURN_LEFT)
        assertThat(TrailJunctionFinder.maneuver(0.0, 150.0, listOf(0.0))).isEqualTo(JunctionManeuver.SHARP_RIGHT)
    }

    @Test
    fun warnsAtAYForkThatOpensSlowly() {
        // The branch is 8 degrees off the trail: 3.5 m away at the arm's reach, 14 m after 100 m.
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), FORK)
            way(2, FORK, at(0, 300), at(0, 400))
            way(3, FORK, at(-14, 300))
        }.build()

        val junction = TrailJunctionFinder.junctions(northbound(), graph).single()

        assertThat(junction.towardsEnd).isEqualTo(JunctionManeuver.KEEP_RIGHT)
    }

    @Test
    fun warnsAtASwitchbackWhereAnotherTrailGoesStraightOn() {
        // The route turns back at the hairpin, its legs 8.5 degrees apart; a trail goes on north.
        val route = profile(at(0, 0), at(0, 100), at(0, 200), at(15, 100), at(30, 0))
        val graph = TestGraph().apply {
            way(1, at(0, 0), at(0, 100), FORK, at(15, 100), at(30, 0))
            way(2, FORK, at(0, 300))
        }.build()

        val junction = TrailJunctionFinder.junctions(route, graph).single()

        assertThat(junction.towardsEnd).isEqualTo(JunctionManeuver.SHARP_RIGHT)
        assertThat(junction.towardsStart).isEqualTo(JunctionManeuver.SHARP_LEFT)
    }

    private fun northbound(): RouteProfile = profile(at(0, 0), at(0, 100), at(0, 200), at(0, 300), at(0, 400))

    private fun profile(vararg points: Point): RouteProfile = RouteProfile.from(
        points.map { RouteCoordinate(latitude = it.latitude, longitude = it.longitude, boundary = it.boundary) }
    )

    private data class Point(val east: Double, val north: Double, val id: Long?, val boundary: RouteBoundary? = null) {
        val latitude: Double get() = BASE_LATITUDE + north / METERS_PER_DEGREE
        val longitude: Double get() = BASE_LONGITUDE + east / (METERS_PER_DEGREE * cos(BASE_LATITUDE * PI / 180.0))
    }

    private class TestGraph {
        private val nodes = LinkedHashMap<Long, TrailGraphNode>()
        private val edges = ArrayList<TrailGraphEdge>()

        fun way(wayId: Long, vararg points: Point, highway: String = "path") {
            val ids = points.map { point ->
                val id = point.id ?: nodeIdOf(point)
                nodes[id] = TrailGraphNode(id, point.latitude, point.longitude)
                id
            }
            for (index in 0 until ids.lastIndex) {
                edges += TrailGraphEdge(
                    id = TrailGraphEdgeId(wayId, index),
                    fromNodeId = ids[index],
                    toNodeId = ids[index + 1],
                    lengthMeters = 0.0,
                    highway = highway
                )
            }
        }

        fun build(): TrailGraph = TrailGraph(nodes.values.toList(), edges)

        private fun nodeIdOf(point: Point): Long = (point.east * 10).toLong() * 1_000_000L + (point.north * 10).toLong()
    }

    private companion object {
        const val BASE_LATITUDE = 47.0
        const val BASE_LONGITUDE = 12.0
        const val METERS_PER_DEGREE = RouteGeometry.METERS_PER_DEGREE_LATITUDE
        val FORK = at(0, 200)
        val FORK_LOW = at(0, 100)
        val FORK_HIGH = at(0, 600)

        fun at(east: Number, north: Number, id: Long? = null, boundary: RouteBoundary? = null) =
            Point(east.toDouble(), north.toDouble(), id, boundary)
    }
}
