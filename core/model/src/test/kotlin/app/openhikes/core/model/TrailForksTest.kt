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
}
