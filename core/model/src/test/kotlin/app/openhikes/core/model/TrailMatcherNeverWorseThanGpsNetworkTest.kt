package app.openhikes.core.model

import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.roundToLong
import kotlin.math.sqrt
import org.junit.Test

/**
 * [TrailMatcherNeverWorseThanGpsTest] past a single two-way fork: three ways across one gap,
 * walked either way, two forks in a row under one gap or two, and a gap beside a pause.
 *
 * With more than two ways a count can settle a path nobody walked where GPS alone settled
 * another path nobody walked: one wrong line for another, which is no worse than GPS alone. What
 * must hold for every count wrong by up to twice its stated error is the guarantee itself: never
 * a confident path nobody walked where GPS alone drew the walked one or asked. And where GPS alone
 * settles every gap on a path inside its count's wide range, the save is GPS alone's to the last
 * point.
 */
class TrailMatcherNeverWorseThanGpsNetworkTest {
    private fun at(eastMeters: Double, northMeters: Double) = GeoCoordinate(
        GapEvidenceFixtures.LATITUDE + GapEvidenceFixtures.north(northMeters),
        GapEvidenceFixtures.LONGITUDE + GapEvidenceFixtures.east(eastMeters)
    )

    private fun graph(nodes: List<GeoCoordinate>, edges: List<Pair<Int, Int>>) = TrailGraph(
        nodes = nodes.mapIndexed { index, node -> TrailGraphNode(index + 1L, node.latitude, node.longitude) },
        edges = edges.mapIndexed { index, (from, to) ->
            TrailGraphEdge(
                id = TrailGraphEdgeId(index + 1L, 0),
                fromNodeId = from + 1L,
                toNodeId = to + 1L,
                lengthMeters = RouteGeometry.distanceMeters(nodes[from], nodes[to]),
                name = "Path ${index + 1}"
            )
        }
    )

    private fun point(coordinate: GeoCoordinate, atSeconds: Long, flags: Int = RecordingPointFlags.NONE) =
        RecordingPoint(
            latitude = coordinate.latitude,
            longitude = coordinate.longitude,
            timestampEpochMillis = START_MILLIS + atSeconds * 1_000L,
            horizontalAccuracyMeters = 5.0,
            elevationMeters = 600.0,
            flags = flags
        )

    private fun length(vararg nodes: GeoCoordinate): Double =
        nodes.toList().zipWithNext { from, to -> RouteGeometry.distanceMeters(from, to) }.sum()

    private fun seconds(meters: Double): Long = GapEvidenceFixtures.secondsToWalk(meters)

    private fun evidence(walkedMeters: Double, relativeError: Double, countError: Double): GapDistanceEvidence {
        val steps = (walkedMeters / STRIDE_METERS * (1 + countError)).roundToLong()
        return StepDistanceEvidence.evidence(
            StepCountSpan(steps, steps),
            StrideCalibration(STRIDE_METERS, relativeError)
        )
    }

    /** Which of [marks] a settled match passes, or `null` when a gap was left for review or not drawn. */
    private fun drew(result: TrailMatchResult, gapLegs: Set<Int>, marks: List<GeoCoordinate>): Set<Int>? {
        val settled =
            result.ambiguousLegCount == 0 && result.legs.filter { it.index + 1 in gapLegs }.all { it.isBridged }
        return if (settled) {
            marks.indices.filter { mark ->
                result.points.any { RouteGeometry.distanceMeters(it.coordinate, marks[mark]) < 1.0 }
            }.toSet()
        } else {
            null
        }
    }

    /** One recording whose [gapLengths] are the walked lengths of its gap legs, keyed by leg. */
    private class Walk(
        val name: String,
        val graph: TrailGraph,
        val points: List<RecordingPoint>,
        val marks: List<GeoCoordinate>,
        val walked: Set<Int>,
        val gapLengths: Map<Int, Double>
    )

    private fun assertNeverWorseThanGpsAlone(walk: Walk) {
        val gpsAloneResult = TrailMatcher.match(walk.points, walk.graph)
        val gpsAlone = drew(gpsAloneResult, walk.gapLengths.keys, walk.marks)
        for (relativeError in RELATIVE_ERRORS) {
            for (eighths in -16..16) {
                val countError = eighths * relativeError / 8
                val evidence = walk.gapLengths.mapValues { (_, meters) -> evidence(meters, relativeError, countError) }
                val result = TrailMatcher.match(walk.points, walk.graph, evidence)
                val drawn = drew(result, walk.gapLengths.keys, walk.marks)
                val worse = drawn != null && drawn != walk.walked && (gpsAlone == null || gpsAlone == walk.walked)
                val case = "${walk.name}, walked ${walk.walked}, GPS alone drew $gpsAlone, drew $drawn, " +
                    "stated error $relativeError, count off $countError"
                assertWithMessage(case).that(worse).isFalse()
                if (gpsAloneResult.ambiguousLegCount == 0 &&
                    evidence.all { (leg, range) -> keepsGps(gpsAloneResult, leg, range) }
                ) {
                    assertWithMessage("$case: no count can rule GPS alone out")
                        .that(GapEvidenceFixtures.fingerprint(result))
                        .isEqualTo(GapEvidenceFixtures.fingerprint(gpsAloneResult))
                }
            }
        }
    }

    /** Whether GPS alone settles the leg ending at point [leg] on a path inside [evidence]'s wide range. */
    private fun keepsGps(gpsAlone: TrailMatchResult, leg: Int, evidence: GapDistanceEvidence): Boolean {
        val matched = gpsAlone.legs[leg - 1]
        val meters = RouteGeometry.lengthMeters(matched.defaultPoints.map { it.coordinate })
        return matched.isBridged && meters in evidence.wideMinimumMeters..evidence.wideMaximumMeters
    }

    private fun offset(branchMeters: Double, spanMeters: Double): Double =
        sqrt((branchMeters / 2) * (branchMeters / 2) - (spanMeters / 2) * (spanMeters / 2))

    /** Three ways from a south junction to a north one, [lengths] long, walked either way. */
    private fun threeWays(lengths: List<Double>, walked: Int, northward: Boolean): Walk {
        val south = at(0.0, 0.0)
        val north = at(0.0, FORK_SPAN_METERS)
        val west = at(-offset(lengths[0], FORK_SPAN_METERS), FORK_SPAN_METERS / 2)
        val east = at(offset(lengths[1], FORK_SPAN_METERS), FORK_SPAN_METERS / 2)
        val far = offset(lengths[2], FORK_SPAN_METERS)
        val farLow = at(far, FORK_SPAN_METERS / 4)
        val farHigh = at(far, FORK_SPAN_METERS * 3 / 4)
        val nodes = listOf(south, west, east, north, farLow, farHigh)
        val graph = graph(nodes, listOf(0 to 1, 1 to 3, 0 to 2, 2 to 3, 0 to 4, 4 to 5, 5 to 3))
        val walkedMeters = listOf(
            length(south, west, north),
            length(south, east, north),
            length(south, farLow, farHigh, north)
        )[walked]
        val (from, to) = if (northward) south to north else north to south
        return Walk(
            name = "three ways $lengths, ${if (northward) "northward" else "southward"}",
            graph = graph,
            points = listOf(point(from, 0L), point(to, seconds(walkedMeters))),
            marks = listOf(west, east, farLow),
            walked = setOf(walked),
            gapLengths = mapOf(1 to walkedMeters)
        )
    }

    /**
     * Two forks in a row, each with a [lengths] pair of branches, walked on [first] (0 or 1) and
     * [second] (2 or 3). [layout] puts one gap over both, a gap over each with a fix at the
     * junction between, or a pause at that junction.
     */
    private fun forksInARow(lengths: List<Double>, first: Int, second: Int, layout: Layout): Walk {
        val west = -offset(lengths[0], FORK_SPAN_METERS)
        val east = offset(lengths[1], FORK_SPAN_METERS)
        val half = FORK_SPAN_METERS / 2
        val nodes = listOf(
            at(0.0, 0.0),
            at(west, half),
            at(east, half),
            at(0.0, FORK_SPAN_METERS),
            at(west, FORK_SPAN_METERS + half),
            at(east, FORK_SPAN_METERS + half),
            at(0.0, 2 * FORK_SPAN_METERS)
        )
        val graph = graph(nodes, listOf(0 to 1, 1 to 3, 0 to 2, 2 to 3, 3 to 4, 4 to 6, 3 to 5, 5 to 6))
        val firstMeters = length(nodes[0], nodes[first + 1], nodes[3])
        val secondMeters = length(nodes[3], nodes[second + 2], nodes[6])
        val reachJunction = seconds(firstMeters)
        val rest = if (layout == Layout.PAUSE_BETWEEN) PAUSE_SECONDS else JUNCTION_FIX_SECONDS
        val points = when (layout) {
            Layout.ONE_GAP -> listOf(point(nodes[0], 0L), point(nodes[6], seconds(firstMeters + secondMeters)))
            Layout.TWO_GAPS, Layout.PAUSE_BETWEEN -> listOf(
                point(nodes[0], 0L),
                point(nodes[3], reachJunction),
                point(
                    nodes[3],
                    reachJunction + rest,
                    if (layout == Layout.PAUSE_BETWEEN) RecordingPointFlags.RESUMED else RecordingPointFlags.NONE
                ),
                point(nodes[6], reachJunction + rest + seconds(secondMeters))
            )
        }
        val gapLengths = if (layout == Layout.ONE_GAP) {
            mapOf(1 to firstMeters + secondMeters)
        } else {
            mapOf(1 to firstMeters, 3 to secondMeters)
        }
        return Walk(
            name = "forks in a row $lengths, $layout",
            graph = graph,
            points = points,
            marks = listOf(nodes[1], nodes[2], nodes[4], nodes[5]),
            walked = setOf(first, second),
            gapLengths = gapLengths
        )
    }

    private enum class Layout { ONE_GAP, TWO_GAPS, PAUSE_BETWEEN }

    @Test
    fun threeWaysAcrossOneGapWalkedEitherWayAreNeverSettledWorseThanGpsAlone() {
        for (lengths in THREE_WAYS) {
            for (walked in 0..2) {
                for (northward in listOf(true, false)) {
                    assertNeverWorseThanGpsAlone(threeWays(lengths, walked, northward))
                }
            }
        }
    }

    @Test
    fun forksInARowAreNeverSettledWorseThanGpsAloneUnderOneGapTwoGapsOrBesideAPause() {
        for (lengths in FORK_PAIRS) {
            for (layout in Layout.entries) {
                for (first in 0..1) {
                    for (second in 2..3) {
                        assertNeverWorseThanGpsAlone(forksInARow(lengths, first, second, layout))
                    }
                }
            }
        }
    }

    private companion object {
        const val STRIDE_METERS = 0.74
        const val START_MILLIS = 1_780_000_000_000L
        const val FORK_SPAN_METERS = 160.0
        const val JUNCTION_FIX_SECONDS = 5L
        const val PAUSE_SECONDS = 600L
        val RELATIVE_ERRORS =
            listOf(StrideCalibrator.MINIMUM_RELATIVE_ERROR, 0.35, StrideCalibrator.MAXIMUM_RELATIVE_ERROR)
        val THREE_WAYS = listOf(listOf(230.0, 300.0, 420.0), listOf(230.0, 400.0, 700.0), listOf(230.0, 260.0, 520.0))
        val FORK_PAIRS = listOf(listOf(230.0, 330.0), listOf(230.0, 420.0), listOf(230.0, 600.0))
    }
}
