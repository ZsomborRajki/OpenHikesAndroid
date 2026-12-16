package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import org.junit.Test

/**
 * The forks a line passes, read off small graphs laid out in metres east and north of one point.
 */
class TrailForksTest {
    private val origin = GeoCoordinate(47.0, 11.0)

    private fun at(east: Double, north: Double): GeoCoordinate = GeoCoordinate(
        latitude = origin.latitude + north / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
        longitude = origin.longitude +
            east / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(origin.latitude * PI / 180.0))
    )

    /** Trails as lists of numbered points; points with the same number are one node. */
    private fun graph(
        points: Map<Long, Pair<Double, Double>>,
        trails: List<List<Long>>,
        highway: String = "path"
    ): TrailGraph {
        val nodes = points.map { (id, point) ->
            val coordinate = at(point.first, point.second)
            TrailGraphNode(id, coordinate.latitude, coordinate.longitude)
        }
        val edges = trails.flatMapIndexed { way, trail ->
            trail.zipWithNext().mapIndexed { index, (from, to) ->
                TrailGraphEdge(
                    id = TrailGraphEdgeId(way.toLong(), index),
                    fromNodeId = from,
                    toNodeId = to,
                    lengthMeters = 1.0,
                    highway = highway
                )
            }
        }
        return TrailGraph(nodes, edges)
    }

    private fun profile(points: List<Pair<Double, Double>>, pausedAt: Set<Int> = emptySet()): RouteProfile =
        RouteProfile.from(
            points.mapIndexed { index, (east, north) ->
                val coordinate = at(east, north)
                RouteCoordinate(
                    latitude = coordinate.latitude,
                    longitude = coordinate.longitude,
                    boundary = if (index in pausedAt) RouteBoundary.PAUSED else null
                )
            }
        )

    /** A straight path north with a parallel path to the west leaving at (0, -100) and rejoining at (0, 100). */
    private val parallelPaths = graph(
        points = mapOf(
            0L to (0.0 to -300.0),
            1L to (0.0 to -100.0),
            2L to (0.0 to 100.0),
            3L to (0.0 to 300.0),
            4L to (-60.0 to 0.0)
        ),
        trails = listOf(listOf(0L, 1L, 2L, 3L), listOf(1L, 4L, 2L))
    )

    @Test
    fun straightPathFindsBothForksWhereTheParallelPathLeavesAndRejoins() {
        val line = profile(listOf(0.0 to -300.0, 0.0 to 300.0))

        val forks = TrailForks.passDistances(line, parallelPaths)

        assertThat(forks).hasSize(2)
        assertThat(forks[0]).isWithin(1.0).of(200.0)
        assertThat(forks[1]).isWithin(1.0).of(400.0)
    }

    @Test
    fun bendWithNoOtherPathIsNoFork() {
        val switchback = graph(
            points = mapOf(0L to (0.0 to -200.0), 1L to (0.0 to 0.0), 2L to (-150.0 to -120.0)),
            trails = listOf(listOf(0L, 1L, 2L))
        )
        val line = profile(listOf(0.0 to -200.0, 0.0 to 0.0, -150.0 to -120.0))

        assertThat(TrailForks.passDistances(line, switchback)).isEmpty()
    }

    @Test
    fun recordingAFewMetresOffThePathStillPassesTheFork() {
        val line = profile(listOf(6.0 to -300.0, 7.0 to -100.0, 5.0 to 300.0))

        assertThat(TrailForks.passDistances(line, parallelPaths)).hasSize(2)
    }

    @Test
    fun forkFurtherOffTheLineThanARecordingWandersIsNotPassed() {
        val line = profile(listOf(40.0 to -300.0, 40.0 to 300.0))

        assertThat(TrailForks.passDistances(line, parallelPaths)).isEmpty()
    }

    @Test
    fun roadsJoinNothing() {
        val crossing = graph(
            points = mapOf(
                0L to (0.0 to -200.0),
                1L to (0.0 to 0.0),
                2L to (0.0 to 200.0),
                3L to (-200.0 to 0.0),
                4L to (200.0 to 0.0)
            ),
            trails = listOf(listOf(0L, 1L, 2L))
        ).let { trail ->
            val road = graph(
                points = mapOf(3L to (-200.0 to 0.0), 1L to (0.0 to 0.0), 4L to (200.0 to 0.0)),
                trails = listOf(listOf(3L, 1L, 4L)),
                highway = "residential"
            )
            trail.copy(edges = trail.edges + road.edges.map { it.copy(id = it.id.copy(wayId = 9L)) })
        }
        val line = profile(listOf(0.0 to -200.0, 0.0 to 200.0))

        assertThat(TrailForks.passDistances(line, crossing)).isEmpty()
    }

    @Test
    fun forkUnderAPauseIsNotPassed() {
        // The line stops 20 m short of the fork and resumes 20 m past it: the paused leg is not walked.
        val line = profile(listOf(0.0 to -300.0, 0.0 to -120.0, 0.0 to -80.0, 0.0 to 300.0), pausedAt = setOf(2))

        val forks = TrailForks.passDistances(line, parallelPaths)

        assertThat(forks).hasSize(1)
        assertThat(forks.single()).isWithin(1.0).of(360.0)
    }

    @Test
    fun outAndBackPassesTheSameForkTwice() {
        val line = profile(listOf(0.0 to -300.0, 0.0 to 0.0, 0.0 to -300.0))

        val forks = TrailForks.passDistances(line, parallelPaths)

        assertThat(forks).hasSize(2)
        assertThat(forks[0]).isWithin(1.0).of(200.0)
        assertThat(forks[1]).isWithin(1.0).of(400.0)
    }

    @Test
    fun nothingIsSaidWithoutAGraphOrWithoutKnowingWhatIsMissing() {
        val line = profile(listOf(0.0 to -300.0, 0.0 to 300.0))

        assertThat(TrailForks.along(line, AssembledTrailGraph(graph = null))).isNull()
        assertThat(
            TrailForks.along(line, AssembledTrailGraph(graph = parallelPaths, isComplete = false))
        ).isNull()
        val whole = requireNotNull(TrailForks.along(line, AssembledTrailGraph(graph = parallelPaths)))
        assertThat(whole.forkMeters).hasSize(2)
        assertThat(whole.uncoveredMeters).isEmpty()
    }

    @Test
    fun groundInAMissingRegionIsUncoveredAndTheRestIsNot() {
        // A tile edge at 12.041015625°E: the first leg stays west of it, the second crosses into the next tile.
        val route = listOf(12.03, 12.035, 12.05).map { RouteCoordinate(latitude = 47.0, longitude = it) }
        val line = RouteProfile.from(route)
        val east = TrailGraphSquareGrid.regionContaining(GeoCoordinate(47.0, 12.05))
        assertThat(TrailGraphSquareGrid.regionContaining(GeoCoordinate(47.0, 12.035))).isNotEqualTo(east)

        val forks = requireNotNull(
            TrailForks.along(
                line,
                AssembledTrailGraph(graph = TrailGraph.Empty, isComplete = false, missingRegions = setOf(east))
            )
        )

        assertThat(forks.forkMeters).isEmpty()
        assertThat(forks.uncoveredMeters).containsExactly(line.distances[1]..line.distances[2])
        assertThat(forks.hasUncoveredBetween(0.0, line.distances[1] - 1.0)).isFalse()
        assertThat(forks.hasUncoveredBetween(0.0, line.distances[1] + 1.0)).isTrue()
    }

    @Test
    fun aTrailSplitIntoTwoWaysWhereItsTagsChangeIsNoFork() {
        val split = graph(
            points = mapOf(0L to (0.0 to -200.0), 1L to (0.0 to 0.0), 2L to (0.0 to 200.0)),
            trails = listOf(listOf(0L, 1L), listOf(1L, 2L))
        )
        val line = profile(listOf(0.0 to -200.0, 0.0 to 200.0))

        assertThat(TrailForks.passDistances(line, split)).isEmpty()
    }

    @Test
    fun aWayMappedTwiceOverTheSameNodesIsNoFork() {
        val doubled = graph(
            points = mapOf(0L to (0.0 to -200.0), 1L to (0.0 to 0.0), 2L to (0.0 to 200.0)),
            trails = listOf(listOf(0L, 1L, 2L), listOf(2L, 1L, 0L))
        )
        val line = profile(listOf(0.0 to -200.0, 0.0 to 200.0))

        assertThat(TrailForks.passDistances(line, doubled)).isEmpty()
    }

    @Test
    fun aLineBendingAtAForkPassesItOnce() {
        // Both legs either side of the bend come within reach of the fork: one pass, where it is.
        val line = profile(listOf(0.0 to -300.0, 2.0 to -100.0, 0.0 to 300.0))

        val forks = TrailForks.passDistances(line, parallelPaths)

        assertThat(forks).hasSize(2)
        assertThat(forks[0]).isWithin(1.0).of(200.0)
    }

    @Test
    fun aForkAtTheLinesFirstAndLastPointIsPassedThere() {
        val line = profile(listOf(0.0 to -100.0, 0.0 to 100.0))

        val forks = TrailForks.passDistances(line, parallelPaths)

        assertThat(forks).hasSize(2)
        assertThat(forks[0]).isWithin(1.0).of(0.0)
        assertThat(forks[1]).isWithin(1.0).of(line.totalDistanceMeters)
    }

    @Test
    fun aForkOnTheDateLineIsFoundFromEitherSide() {
        val nodes = listOf(
            TrailGraphNode(0L, -17.0, 179.999),
            TrailGraphNode(1L, -17.0, 180.0),
            TrailGraphNode(2L, -17.0, -179.999),
            TrailGraphNode(3L, -17.001, 180.0)
        )
        val edges = listOf(0L to 1L, 1L to 2L, 1L to 3L).mapIndexed { index, (from, to) ->
            TrailGraphEdge(TrailGraphEdgeId(index.toLong(), 0), from, to, lengthMeters = 1.0, highway = "path")
        }
        val line = RouteProfile.from(
            listOf(179.999, 179.9995, -179.9995, -179.999).map { RouteCoordinate(latitude = -17.0, longitude = it) }
        )

        val forks = TrailForks.passDistances(line, TrailGraph(nodes, edges))

        assertThat(forks).hasSize(1)
        assertThat(forks.single()).isWithin(1.0).of(line.totalDistanceMeters / 2.0)
    }

    @Test
    fun groundPastTheLastPassKeptIsUncovered() {
        // A fork every 50 m on a straight path, more than one line is given passes for.
        val count = TrailForks.PASS_BUDGET + 10
        val spacing = 50.0
        val points = (0..count).associate { it.toLong() to (0.0 to it * spacing) } +
            (0..count).associate { (100_000L + it) to (-30.0 to it * spacing) }
        val trails = listOf((0L..count.toLong()).toList()) +
            (0..count).map { listOf(it.toLong(), 100_000L + it) }
        val line = profile(listOf(0.0 to 0.0, 0.0 to count * spacing))

        val forks = requireNotNull(TrailForks.along(line, AssembledTrailGraph(graph = graph(points, trails))))

        assertThat(forks.forkMeters).hasSize(TrailForks.PASS_BUDGET)
        val lastKept = forks.forkMeters.last()
        assertThat(forks.isUncovered(lastKept - 10.0)).isFalse()
        assertThat(forks.isUncovered(lastKept + 10.0)).isTrue()
        assertThat(forks.isUncovered(line.totalDistanceMeters)).isTrue()
    }
}
