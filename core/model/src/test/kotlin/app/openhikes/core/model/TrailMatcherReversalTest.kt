package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.PI
import kotlin.math.cos
import org.junit.Test

/**
 * Transitions that walk on to a node and straight back over the stretch they just walked.
 *
 * OpenStreetMap can draw one stretch of trail twice: two ways over the same two nodes, or one way
 * out to a node and back over them. Each drawing is an edge of its own, so a turn is told by the
 * two nodes walked between, never by the edge. Without a pedometer's count such a turn is drawn
 * only by GPS scatter; with one it can be the hike, and stays eligible.
 */
class TrailMatcherReversalTest {
    private val start = 1_750_000_000_000L

    private fun point(
        latitude: Double,
        longitude: Double,
        atSeconds: Long,
        accuracy: Double = 5.0,
        flags: Int = RecordingPointFlags.NONE
    ) = RecordingPoint(
        latitude = latitude,
        longitude = longitude,
        timestampEpochMillis = start + atSeconds * 1_000L,
        horizontalAccuracyMeters = accuracy,
        elevationMeters = 600.0,
        flags = flags
    )

    /** One straight way east along latitude 47.63 through [longitudes], a node at each, numbered from 1. */
    private fun straightWay(vararg longitudes: Double): TrailGraph {
        val nodes = longitudes.mapIndexed { offset, longitude -> TrailGraphNode(offset + 1L, LATITUDE, longitude) }
        val edges = nodes.zipWithNext().mapIndexed { segment, (from, to) ->
            TrailGraphEdge(
                id = TrailGraphEdgeId(WAY, segment),
                fromNodeId = from.id,
                toNodeId = to.id,
                lengthMeters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate),
                name = "Lake Path"
            )
        }
        return TrailGraph(nodes, edges)
    }

    /** Two edges of about 150 m, the second ending in node 3 with nothing beyond. */
    private fun deadEndWay(): TrailGraph = straightWay(12.8600, 12.8620, END_LONGITUDE)

    /**
     * [deadEndWay] with its second edge drawn twice: by a second way from node 2 to node 3, or,
     * [backAlongTheWay], by the same way going on from node 3 back to node 2. The second drawing
     * carries other tags, which say nothing about where the path is.
     */
    private fun deadEndWayDrawnTwice(backAlongTheWay: Boolean): TrailGraph {
        val way = deadEndWay()
        val lastEdge = way.edges[1]
        val twin = TrailGraphEdge(
            id = if (backAlongTheWay) TrailGraphEdgeId(WAY, 2) else TrailGraphEdgeId(TWIN_WAY, 0),
            fromNodeId = if (backAlongTheWay) 3 else 2,
            toNodeId = if (backAlongTheWay) 2 else 3,
            lengthMeters = lastEdge.lengthMeters,
            name = "Lake Path",
            surface = "gravel",
            sacScale = "hiking"
        )
        return TrailGraph(way.nodes, way.edges + twin)
    }

    /** A fix 8 m short of node 3 of [deadEndWay], [side] times 7.5 m north of the trail. */
    private fun fixShortOfTheEnd(
        side: Double,
        atSeconds: Long,
        accuracy: Double = 5.0,
        flags: Int = RecordingPointFlags.NONE
    ) = point(LATITUDE + side * north(7.5), END_LONGITUDE - east(8.0), atSeconds, accuracy, flags)

    /** Six fixes up the way that stop 8 m short of its end, the last two scattered either side. */
    private fun recordingShortOfTheEnd(accuracy: Double, pausedBefore: Int?): List<RecordingPoint> {
        val fixes = listOf(
            point(LATITUDE, 12.8605, 0, accuracy),
            point(LATITUDE, 12.8615, 30, accuracy),
            point(LATITUDE, 12.8625, 60, accuracy),
            point(LATITUDE, 12.8633, 90, accuracy),
            fixShortOfTheEnd(side = 1.0, atSeconds = 110, accuracy = accuracy),
            fixShortOfTheEnd(side = -1.0, atSeconds = 120, accuracy = accuracy)
        )
        return fixes.mapIndexed { idx, fix ->
            if (idx == pausedBefore) {
                fix.copy(
                    timestampEpochMillis = fix.timestampEpochMillis + PAUSE_SECONDS * 1_000L,
                    flags = RecordingPointFlags.RESUMED
                )
            } else if (pausedBefore != null && idx > pausedBefore) {
                fix.copy(timestampEpochMillis = fix.timestampEpochMillis + PAUSE_SECONDS * 1_000L)
            } else {
                fix
            }
        }
    }

    private fun candidate(
        fix: RecordingPoint,
        edgeId: TrailGraphEdgeId,
        index: TrailGraphIndex
    ): TrailMatcherCandidate {
        val edge = index.edges.indexOfFirst { it.id == edgeId }
        assertThat(edge).isAtLeast(0)
        return TrailMatcherRouting.candidates(index, fix).first { it.edgeIndex == edge }
    }

    private fun nodeThree(index: TrailGraphIndex): GeoCoordinate = index.nodes.getValue(3L).coordinate

    @Test
    fun fixesShortOfTheEndStayOnTheEdgeEvenWithinTheirAccuracyOfIt() {
        for (accuracy in listOf(5.0, 10.0)) {
            val index = TrailGraphIndex(deadEndWay(), TrailGraphIndex.Network.TRAILS)
            val northern = fixShortOfTheEnd(side = 1.0, atSeconds = 0, accuracy = accuracy)
            val southern = fixShortOfTheEnd(side = -1.0, atSeconds = 10, accuracy = accuracy)
            val parameters = TrailMatcher.transitionParameters(northern, southern, evidence = null)
            assertThat(parameters.expectedDistance).isWithin(0.1).of(15.0)

            val transition = TrailMatcherRouting.transition(
                index = index,
                start = candidate(northern, TrailGraphEdgeId(WAY, 1), index),
                end = candidate(southern, TrailGraphEdgeId(WAY, 1), index),
                parameters = parameters
            )

            assertThat(transition).isNotNull()
            assertThat(transition!!.distanceMeters).isLessThan(0.1)
            assertThat(transition.coordinates).hasSize(2)
            assertThat(transition.coordinates.all { RouteGeometry.distanceMeters(it, nodeThree(index)) > 7.9 })
                .isTrue()
        }
    }

    @Test
    fun transitionNeverTurnsOntoAnotherDrawingOfTheSameStretch() {
        for (backAlongTheWay in listOf(false, true)) {
            val index = TrailGraphIndex(deadEndWayDrawnTwice(backAlongTheWay), TrailGraphIndex.Network.TRAILS)
            val northern = fixShortOfTheEnd(side = 1.0, atSeconds = 0)
            val southern = fixShortOfTheEnd(side = -1.0, atSeconds = 10)
            val twinId = if (backAlongTheWay) TrailGraphEdgeId(WAY, 2) else TrailGraphEdgeId(TWIN_WAY, 0)
            val from = candidate(northern, TrailGraphEdgeId(WAY, 1), index)
            val parameters = TrailMatcher.transitionParameters(northern, southern, evidence = null)

            val across = TrailMatcherRouting.transition(index, from, candidate(southern, twinId, index), parameters)
            val along = TrailMatcherRouting.transition(
                index,
                from,
                candidate(southern, TrailGraphEdgeId(WAY, 1), index),
                parameters
            )

            assertThat(across).isNull()
            assertThat(along!!.distanceMeters).isLessThan(0.1)
        }
    }

    @Test
    fun recordingShortOfAStretchDrawnTwiceEndsWhereTheSingleDrawingDoes() {
        for (accuracy in listOf(5.0, 10.0, 15.0)) {
            for (pausedBefore in listOf(null, 2, 5)) {
                val points = recordingShortOfTheEnd(accuracy, pausedBefore)
                val once = TrailMatcher.match(points, deadEndWay())
                assertThat(once.matchedLegCount).isGreaterThan(0)
                assertThat(once.points.maxOf { it.longitude }).isLessThan(END_LONGITUDE - east(4.0))

                for (backAlongTheWay in listOf(false, true)) {
                    val twice = TrailMatcher.match(points, deadEndWayDrawnTwice(backAlongTheWay))
                    val case = "accuracy $accuracy, paused before $pausedBefore, back along $backAlongTheWay"

                    assertWithMessage(case).that(twice.points.map { it.coordinate })
                        .isEqualTo(once.points.map { it.coordinate })
                    assertWithMessage(case).that(RouteGeometry.lengthMeters(twice.points.map { it.coordinate }))
                        .isWithin(1e-6)
                        .of(RouteGeometry.lengthMeters(once.points.map { it.coordinate }))
                    assertWithMessage(case).that(twice.matchedLegCount).isEqualTo(once.matchedLegCount)
                    assertWithMessage(case).that(twice.ambiguousLegCount).isEqualTo(0)
                    assertWithMessage(case).that(once.ambiguousLegCount).isEqualTo(0)
                    assertWithMessage(case).that(twice.points.count { it.hasFlag(RecordingPointFlags.RESUMED) })
                        .isEqualTo(if (pausedBefore == null) 0 else 1)
                }
            }
        }
    }

    /** Three drawings of the last edge, both ways round, turn no more than two: any pair is the same spur. */
    @Test
    fun recordingShortOfAStretchDrawnThreeTimesEndsWhereTheSingleDrawingDoes() {
        val way = deadEndWay()
        val lastEdge = way.edges[1]
        val thrice = TrailGraph(
            way.nodes,
            way.edges +
                lastEdge.copy(id = TrailGraphEdgeId(TWIN_WAY, 0)) +
                lastEdge.copy(id = TrailGraphEdgeId(WAY, 2), fromNodeId = 3, toNodeId = 2) +
                lastEdge.copy(id = TrailGraphEdgeId(THIRD_WAY, 0), fromNodeId = 3, toNodeId = 2)
        )
        for (accuracy in listOf(5.0, 10.0, 15.0)) {
            for (pausedBefore in listOf(null, 2, 5)) {
                val points = recordingShortOfTheEnd(accuracy, pausedBefore)
                val case = "accuracy $accuracy, paused before $pausedBefore"

                assertWithMessage(case).that(TrailMatcher.match(points, thrice).points.map { it.coordinate })
                    .isEqualTo(TrailMatcher.match(points, way).points.map { it.coordinate })
            }
        }
    }

    /**
     * One fix 2 m short of node 2 on the first edge and the other 8 m short of node 3 on a 14 m
     * second edge: on to node 3 and back is nearer the 17 m expected than the 8 m of trail between
     * them, whichever end of the path it turns at.
     */
    @Test
    fun pathNeverDoublesBackAlongTheEdgeItLeavesOrJoins() {
        val nodeThreeLongitude = 12.8620 + east(14.0)
        val index = TrailGraphIndex(
            straightWay(12.8600, 12.8620, nodeThreeLongitude, END_LONGITUDE),
            TrailGraphIndex.Network.TRAILS
        )
        for (eastbound in listOf(false, true)) {
            val onTheFirst = point(LATITUDE + north(7.5), 12.8620 - east(2.0), if (eastbound) 0 else 10)
            val onTheSecond = point(LATITUDE - north(7.5), nodeThreeLongitude - east(8.0), if (eastbound) 10 else 0)
            val (first, second) = if (eastbound) onTheFirst to onTheSecond else onTheSecond to onTheFirst
            val parameters = TrailMatcher.transitionParameters(first, second, evidence = null)
            assertThat(parameters.expectedDistance).isWithin(0.1).of(17.0)

            val transition = TrailMatcherRouting.transition(
                index = index,
                start = candidate(first, TrailGraphEdgeId(WAY, if (eastbound) 0 else 1), index),
                end = candidate(second, TrailGraphEdgeId(WAY, if (eastbound) 1 else 0), index),
                parameters = parameters
            )

            assertThat(transition!!.distanceMeters).isWithin(0.1).of(8.0)
            assertThat(transition.coordinates.all { RouteGeometry.distanceMeters(it, nodeThree(index)) > 7.9 })
                .isTrue()
        }
    }

    /**
     * 77.84 m counted between two fixes 11.12 m apart on one edge: the hiker walked to the end of
     * the dead end and back, so the matched line turns there, over one drawing or two.
     */
    @Test
    fun distanceEvidenceKeepsAWalkToTheEndAndBack() {
        val nodeOne = GeoCoordinate(47.6300, 12.8600)
        val nodeTwo = GeoCoordinate(47.6310, 12.8600)
        val edge = TrailGraphEdge(
            id = TrailGraphEdgeId(WAY, 0),
            fromNodeId = 1,
            toNodeId = 2,
            lengthMeters = RouteGeometry.distanceMeters(nodeOne, nodeTwo),
            name = "Out and Back Trail"
        )
        val nodes = listOf(
            TrailGraphNode(1, nodeOne.latitude, nodeOne.longitude),
            TrailGraphNode(2, nodeTwo.latitude, nodeTwo.longitude)
        )
        val graphs = listOf(
            TrailGraph(nodes, listOf(edge)),
            TrailGraph(nodes, listOf(edge, edge.copy(id = TrailGraphEdgeId(TWIN_WAY, 0), fromNodeId = 2, toNodeId = 1)))
        )
        val points = listOf(
            point(47.6303, 12.8600, atSeconds = 0),
            point(47.6304, 12.8600, atSeconds = 720)
        )
        assertThat(RouteGeometry.distanceMeters(points[0].coordinate, points[1].coordinate))
            .isWithin(0.01)
            .of(11.12)
        val counted = RouteGeometry.distanceMeters(nodeOne, points[0].coordinate) +
            RouteGeometry.distanceMeters(nodeOne, points[1].coordinate)
        assertThat(counted).isWithin(0.01).of(77.84)

        for (graph in graphs) {
            val result = TrailMatcher.match(
                points,
                graph,
                gapDistances = mapOf(1 to GapDistanceEvidence.exact(counted))
            )

            assertThat(result.matchedLegCount).isEqualTo(1)
            assertThat(result.ambiguousLegCount).isEqualTo(0)
            assertThat(result.didMoveRoute).isTrue()
            assertThat(result.points.size).isGreaterThan(2)
            assertThat(result.points.minOf { it.latitude }).isEqualTo(47.6300)
            assertThat(RouteGeometry.lengthMeters(result.points.map { it.coordinate })).isWithin(0.01).of(counted)
        }
    }

    /** A walk east on the lakeside path and back west on a parallel path 60 m north turns at no node. */
    @Test
    fun parallelPathsBetweenTheSameNodesStayALoop() {
        val westEnd = TrailGraphNode(1, LATITUDE, 12.8600)
        val eastEnd = TrailGraphNode(2, LATITUDE, 12.8620)
        val upper = TrailGraphNode(3, LATITUDE + north(60.0), 12.8610)
        fun edge(segment: Int, from: TrailGraphNode, to: TrailGraphNode, way: Long) = TrailGraphEdge(
            id = TrailGraphEdgeId(way, segment),
            fromNodeId = from.id,
            toNodeId = to.id,
            lengthMeters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate),
            name = if (way == WAY) "Lake Path" else "Upper Path"
        )
        val graph = TrailGraph(
            nodes = listOf(westEnd, eastEnd, upper),
            edges = listOf(
                edge(0, westEnd, eastEnd, WAY),
                edge(0, eastEnd, upper, TWIN_WAY),
                edge(1, upper, westEnd, TWIN_WAY)
            )
        )
        val points = listOf(
            point(LATITUDE, 12.8604, 0),
            point(LATITUDE, 12.8614, 40),
            point(LATITUDE + north(30.0), 12.8615, 80),
            point(LATITUDE + north(30.0), 12.8605, 120),
            point(LATITUDE + north(12.0), 12.8602, 160)
        )

        val result = TrailMatcher.match(points, graph)

        assertThat(result.matchedLegCount).isEqualTo(4)
        val line = result.points.map { it.coordinate }
        assertThat(line.any { RouteGeometry.distanceMeters(it, eastEnd.coordinate) < 0.1 }).isTrue()
        assertThat(line.any { RouteGeometry.distanceMeters(it, upper.coordinate) < 0.1 }).isTrue()
    }

    private companion object {
        const val LATITUDE = 47.63
        const val END_LONGITUDE = 12.8640
        const val WAY = 10L
        const val TWIN_WAY = 11L
        const val THIRD_WAY = 12L
        const val PAUSE_SECONDS = 600L

        fun north(meters: Double): Double = meters / RouteGeometry.METERS_PER_DEGREE_LATITUDE

        fun east(meters: Double): Double =
            meters / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(LATITUDE * PI / 180.0))
    }
}
