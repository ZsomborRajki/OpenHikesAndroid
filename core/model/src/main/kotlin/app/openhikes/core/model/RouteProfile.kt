package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Single plotted elevation profile point along a route's cumulative distance axis.
 */
data class ElevationSample(
    val distanceMeters: Double,
    val elevationMeters: Double,
    val resumesAfterPause: Boolean = false
)

/**
 * Full-resolution elevation extremes and deadband totals for a route.
 */
data class RouteElevationSummary(
    val lowMeters: Double?,
    val highMeters: Double?,
    val gainMeters: Double?,
    val lossMeters: Double?
) {
    fun toRouteClimb(): RouteClimb? = if (gainMeters != null && lossMeters != null) {
        RouteClimb(gainMeters = gainMeters, lossMeters = lossMeters)
    } else {
        null
    }
}

/**
 * Per-segment summary derived from walked pieces separated by pause boundaries.
 */
data class RouteSegmentSummary(
    val index: Int,
    val distanceMeters: Double,
    val elevationGainMeters: Double?,
    val elevationLossMeters: Double?,
    val pointCount: Int
)

/**
 * Result of projecting an arbitrary coordinate onto a walked leg of a [RouteProfile].
 */
data class RouteProjection(
    val distanceAlongRouteMeters: Double,
    val offRouteMeters: Double,
    val projectedCoordinate: GeoCoordinate,
    /** Which way the trail runs there, in degrees from north; `null` on a trail of one point. */
    val legBearingDegrees: Double? = null
)

internal data class ElevationSampleSeries(val plotted: List<ElevationSample>, val raw: List<ElevationSample>)

/**
 * Precomputed distance and elevation index for a hike route.
 * Built off the main thread once per route revision so chart scrubbing resolves in O(log n).
 */
class RouteProfile private constructor(
    val coordinates: List<GeoCoordinate>,
    val distances: List<Double>,
    private val elevationSeries: ElevationSampleSeries,
    val pauseDistances: List<Double>,
    val trailRuns: TrailRuns,
    val elevation: RouteElevationSummary,
    val segments: List<RouteSegmentSummary>,
    val boundingBox: GeoBoundingBox?
) {
    val pausedSegments: Set<Int> = trailRuns.pausedLegs.toSet()
    val samples: List<ElevationSample>
        get() = elevationSeries.plotted

    internal val rawElevationSamples: List<ElevationSample>
        get() = elevationSeries.raw

    private val sampleDistances: List<Double> = samples.map { it.distanceMeters }

    val totalDistanceMeters: Double
        get() = distances.lastOrNull() ?: 0.0

    val elevationRange: ClosedFloatingPointRange<Double>?
        get() {
            var minElev = Double.POSITIVE_INFINITY
            var maxElev = Double.NEGATIVE_INFINITY
            var found = false
            for (sample in samples) {
                val elev = sample.elevationMeters
                if (!elev.isFinite()) continue
                if (elev < minElev) minElev = elev
                if (elev > maxElev) maxElev = elev
                found = true
            }
            return if (found) minElev..maxElev else null
        }

    fun fractionComplete(distanceMeters: Double): Double? {
        val total = totalDistanceMeters
        if (total <= 0.0) return null
        return (distanceMeters / total).coerceIn(0.0, 1.0)
    }

    fun remainingDistanceMeters(distanceMeters: Double): Double =
        (totalDistanceMeters - distanceMeters).coerceAtLeast(0.0)

    fun coordinateAt(distanceMeters: Double): GeoCoordinate? {
        val firstDistance = distances.firstOrNull()
        val lastDistance = distances.lastOrNull()
        return if (firstDistance == null || lastDistance == null) {
            null
        } else {
            when {
                distanceMeters <= firstDistance -> coordinates.firstOrNull()
                distanceMeters >= lastDistance -> coordinates[distances.partitionPoint { it < lastDistance }]
                else -> coordinateOnLeg(
                    arrivingAtIndex = distances.partitionPoint { it < distanceMeters }.coerceIn(1, distances.lastIndex),
                    distanceMeters = distanceMeters
                )
            }
        }
    }

    /**
     * The coordinate [distanceMeters] along the route, kept to the points of [run]: a distance before
     * or past them gives the run's own end, so nothing is read across the pauses around it.
     */
    internal fun coordinateInRun(run: IntRange, distanceMeters: Double): GeoCoordinate = when {
        distanceMeters <= distances[run.first] -> coordinates[run.first]
        distanceMeters >= distances[run.last] -> coordinates[run.last]
        else -> coordinateOnLeg(
            arrivingAtIndex = distances.partitionPoint(run.first + 1, run.last) { it < distanceMeters },
            distanceMeters = distanceMeters
        )
    }

    /** The coordinate [distanceMeters] along the route on the leg that ends at [arrivingAtIndex]. */
    private fun coordinateOnLeg(arrivingAtIndex: Int, distanceMeters: Double): GeoCoordinate {
        val lower = arrivingAtIndex - 1
        val span = distances[arrivingAtIndex] - distances[lower]
        return if (span <= 0.0) {
            coordinates[arrivingAtIndex]
        } else {
            val fraction = (distanceMeters - distances[lower]) / span
            RouteGeometry.interpolate(coordinates[lower], coordinates[arrivingAtIndex], fraction)
        }
    }

    fun sampleAt(distanceMeters: Double): ElevationSample? = if (samples.isEmpty()) {
        null
    } else {
        samples[nearestIndex(sampleDistances, distanceMeters)]
    }

    /**
     * Route coordinate runs covering [covering] (interpolated at both bounds and split across
     * route pauses), or empty when the clipped range has zero length.
     */
    fun stretches(covering: ClosedFloatingPointRange<Double>): List<List<GeoCoordinate>> {
        val lower = max(0.0, covering.start)
        val upper = min(covering.endInclusive, totalDistanceMeters)
        val end = if (lower.isFinite() && upper.isFinite() && upper > lower) coordinateAt(upper) else null
        val first = distances.partitionPoint { it <= lower }
        val last = distances.partitionPoint { it < upper }
        val start = if (end != null) startAt(lower, arrivingAtIndex = first) else null
        if (end == null || start == null) return emptyList()

        val pieces = ArrayList<List<GeoCoordinate>>()
        val piece = ArrayList<GeoCoordinate>()
        piece.add(start)
        val limit = max(first, last)
        for (index in first until limit) {
            if (index > first && pausedSegments.contains(index - 1)) {
                pieces.add(piece.toList())
                piece.clear()
            }
            piece.add(coordinates[index])
        }
        piece.add(end)
        pieces.add(piece.toList())
        return pieces.filter { it.size > 1 }
    }

    private fun startAt(distanceMeters: Double, arrivingAtIndex: Int): GeoCoordinate? =
        if (arrivingAtIndex <= 0 || arrivingAtIndex >= coordinates.size) {
            coordinateAt(distanceMeters)
        } else {
            coordinateOnLeg(arrivingAtIndex, distanceMeters)
        }

    /**
     * Projects [coordinate] onto the walked legs of the route: the closest point, or, among the
     * projections tied with it, the one on a leg that runs the way of [headingDegrees], and then
     * the one nearest along the route to [nearDistanceMeters] (the start without it).
     *
     * With [nearDistanceMeters], the last match, the search keeps to a window around it while the
     * trail is in reach there, unless it [searchesWholeRoute]. A course overrules the last match on
     * the single fix it is given for, so a follow asks through [FollowAnchor], which moves to the
     * course's answer only once it keeps disagreeing.
     */
    fun nearestPoint(
        coordinate: GeoCoordinate,
        nearDistanceMeters: Double? = null,
        headingDegrees: Double? = null,
        preferDistance: ((Double) -> Boolean)? = null,
        searchesWholeRoute: Boolean = false
    ): RouteProjection? = when {
        coordinates.isEmpty() -> null
        coordinates.size == 1 -> {
            val only = coordinates[0]
            RouteProjection(
                distanceAlongRouteMeters = 0.0,
                offRouteMeters = RouteGeometry.distanceMeters(coordinate, only),
                projectedCoordinate = only
            )
        }
        else -> projectOntoWalkedSegments(
            coordinate = coordinate,
            window = nearDistanceMeters?.takeUnless { searchesWholeRoute }?.let(::candidateSegmentRange),
            anchorMeters = nearDistanceMeters ?: 0.0,
            headingDegrees = headingDegrees,
            preferDistance = preferDistance
        )
    }

    private fun projectOntoWalkedSegments(
        coordinate: GeoCoordinate,
        window: IntRange?,
        anchorMeters: Double,
        headingDegrees: Double?,
        preferDistance: ((Double) -> Boolean)?
    ): RouteProjection? {
        val fullLastIndex = coordinates.lastIndex - 1
        val initialRange = window ?: (0..fullLastIndex)
        val candidates = ArrayList<NearestCandidate>()
        val windowBest = collectCandidates(coordinate, initialRange, candidates, null)
        var best = windowBest
        if (window != null &&
            (windowBest == null || windowBest.offRouteMeters > FOLLOW_MATCH_THRESHOLD_METERS)
        ) {
            val windowCount = candidates.size
            if (initialRange.first > 0) {
                best = collectCandidates(coordinate, 0 until initialRange.first, candidates, best)
            }
            if (initialRange.last < fullLastIndex) {
                best = collectCandidates(coordinate, (initialRange.last + 1)..fullLastIndex, candidates, best)
            }
            if (windowBest != null &&
                best != null &&
                keepsWindowReading(windowBest.offRouteMeters, best.offRouteMeters)
            ) {
                candidates.subList(windowCount, candidates.size).clear()
                best = windowBest
            }
        }
        val closest = best ?: return null
        val winner = breakTie(
            candidates = candidates,
            best = closest,
            anchorMeters = anchorMeters,
            headingDegrees = headingDegrees,
            preferDistance = preferDistance
        )
        val projected = RouteGeometry.interpolate(
            coordinates[winner.segmentIndex],
            coordinates[winner.segmentIndex + 1],
            winner.fraction
        )
        return RouteProjection(
            distanceAlongRouteMeters = winner.distanceAlongRoute,
            offRouteMeters = winner.offRouteMeters,
            projectedCoordinate = projected,
            legBearingDegrees = winner.bearingDegrees
        )
    }

    /**
     * How far [coordinate] is from the leg [on] lies on, which runs [bearingDegrees]. A match stays as
     * near the last one as the tolerance lets it, so its own [RouteProjection.offRouteMeters] can be up
     * to that much more.
     */
    internal fun offLegMeters(coordinate: GeoCoordinate, on: RouteProjection, bearingDegrees: Double): Double {
        val candidates = ArrayList<NearestCandidate>()
        collectCandidates(
            coordinate,
            candidateSegmentRange(on.distanceAlongRouteMeters, SAME_LEG_METERS),
            candidates,
            null
        )
        return candidates
            .filter { it.runsWithin(SAME_LEG_DEGREES, bearingDegrees) }
            .minOfOrNull { it.offRouteMeters } ?: on.offRouteMeters
    }

    private fun candidateSegmentRange(
        referenceDistance: Double,
        reachMeters: Double = CONTINUITY_WINDOW_METERS
    ): IntRange {
        val lowDist = (referenceDistance - reachMeters).coerceAtLeast(0.0)
        val highDist = (referenceDistance + reachMeters).coerceAtMost(totalDistanceMeters)
        val startIdx = (distances.partitionPoint { it < lowDist } - 1).coerceIn(0, coordinates.lastIndex - 1)
        val endIdx = distances.partitionPoint { it < highDist }.coerceIn(startIdx, coordinates.lastIndex - 1)
        return startIdx..endIdx
    }

    private fun collectCandidates(
        coordinate: GeoCoordinate,
        range: IntRange,
        target: MutableList<NearestCandidate>,
        currentBest: NearestCandidate?
    ): NearestCandidate? {
        var best = currentBest
        for (index in range) {
            if (pausedSegments.contains(index)) continue
            val proj = RouteGeometry.project(coordinate, coordinates[index], coordinates[index + 1])
            val along = distances[index] + proj.fraction * (distances[index + 1] - distances[index])
            val candidate = NearestCandidate(
                segmentIndex = index,
                fraction = proj.fraction,
                distanceAlongRoute = along,
                offRouteMeters = proj.offRouteMeters,
                dx = proj.dx,
                dy = proj.dy
            )
            target.add(candidate)
            if (best == null || candidate.offRouteMeters < best.offRouteMeters) {
                best = candidate
            }
        }
        return best
    }

    private fun breakTie(
        candidates: List<NearestCandidate>,
        best: NearestCandidate,
        anchorMeters: Double,
        headingDegrees: Double?,
        preferDistance: ((Double) -> Boolean)?
    ): NearestCandidate {
        val rawThreshold = best.offRouteMeters + TIE_BREAK_TOLERANCE_METERS
        val threshold = if (best.offRouteMeters <= FOLLOW_MATCH_THRESHOLD_METERS) {
            minOf(rawThreshold, FOLLOW_MATCH_THRESHOLD_METERS)
        } else {
            rawThreshold
        }
        val tied = candidates.filter { it.offRouteMeters <= threshold }
        val preferred = if (preferDistance != null) {
            tied.filter { candidate -> preferDistance(candidate.distanceAlongRoute) }.ifEmpty { tied }
        } else {
            tied
        }
        val pool = if (headingDegrees != null) {
            preferred.filter { it.runsWithin(RIGHT_ANGLE_DEGREES, headingDegrees) }.ifEmpty { preferred }
        } else {
            preferred
        }
        return pool.minWithOrNull(
            compareBy<NearestCandidate> { abs(it.distanceAlongRoute - anchorMeters) }
                .thenBy { it.offRouteMeters }
        ) ?: best
    }

    private data class NearestCandidate(
        val segmentIndex: Int,
        val fraction: Double,
        val distanceAlongRoute: Double,
        val offRouteMeters: Double,
        val dx: Double,
        val dy: Double
    ) {
        val bearingDegrees: Double
            get() = (kotlin.math.atan2(dx, dy) * RAD_TO_DEG + FULL_TURN_DEGREES) % FULL_TURN_DEGREES

        fun runsWithin(degrees: Double, headingDegrees: Double): Boolean =
            RouteGeometry.bearingDifference(bearingDegrees, headingDegrees) < degrees
    }

    private fun nearestIndex(sorted: List<Double>, target: Double): Int {
        val pos = sorted.partitionPoint { it < target }
        return when {
            pos == 0 -> 0
            pos >= sorted.size -> sorted.lastIndex
            else -> {
                val before = pos - 1
                if (abs(sorted[pos] - target) < abs(target - sorted[before])) pos else before
            }
        }
    }

    companion object {
        const val PLOTTED_SAMPLE_BUDGET = 500
        const val FOLLOW_MATCH_THRESHOLD_METERS = 75.0
        const val TIE_BREAK_TOLERANCE_METERS = 20.0
        const val CONTINUITY_WINDOW_METERS = 1_000.0

        /** A little more than a match may lag behind the hiker, [TIE_BREAK_TOLERANCE_METERS]. */
        private const val SAME_LEG_METERS = 25.0

        /** Less than any hairpin turns, more than one leg winds. */
        private const val SAME_LEG_DEGREES = 60.0
        private const val ENDPOINT_RESERVE = 2
        private const val BUCKET_SAMPLE_COUNT = 2
        private const val FULL_TURN_DEGREES = 360.0
        private const val RIGHT_ANGLE_DEGREES = 90.0
        private const val RAD_TO_DEG = 180.0 / kotlin.math.PI

        /**
         * Whether a fix with no trail in reach in the window around the last match is still read
         * there, [windowClosestMeters] off, though the route's closest point, [routeClosestMeters]
         * off, lies outside it.
         *
         * Yes while that point is on the trail and the window's is tied with it. On an out-and-back
         * whose legs are 5 m apart, a hiker at a viewpoint 76 m from the way out stands 71 m from
         * the way back, kilometres along: taken, it would keep the follow on the way back for the
         * rest of the walk. The window's reading stands, off the trail for the moment. Only a
         * point nearer by more than the tolerance is the hiker somewhere else.
         */
        private fun keepsWindowReading(windowClosestMeters: Double, routeClosestMeters: Double): Boolean =
            routeClosestMeters <= FOLLOW_MATCH_THRESHOLD_METERS &&
                windowClosestMeters <= routeClosestMeters + TIE_BREAK_TOLERANCE_METERS

        fun from(route: List<RouteCoordinate>): RouteProfile {
            val runs = route.toTrailRuns()
            val pausedSegments = runs.pausedLegs.toSet()
            val coordinates = ArrayList<GeoCoordinate>(route.size)
            val distances = ArrayList<Double>(route.size)
            val rawSamples = ArrayList<ElevationSample>()
            val pauseDistances = ArrayList<Double>()
            val accumulator = ElevationAccumulator()

            var cumulative = 0.0
            var previous: RouteCoordinate? = null
            for (index in route.indices) {
                val point = route[index]
                val coord = point.coordinate
                val leg = previous?.let { RouteGeometry.legMeters(it, point) } ?: 0.0
                cumulative += leg
                previous = point
                coordinates.add(coord)
                distances.add(cumulative)

                val resumes = pausedSegments.contains(index - 1)
                if (resumes && pauseDistances.lastOrNull() != cumulative) {
                    pauseDistances.add(cumulative)
                }
                accumulator.record(point)
                val elev = point.elevationMeters
                if (elev != null && elev.isFinite()) {
                    appendSample(
                        ElevationSample(
                            distanceMeters = cumulative,
                            elevationMeters = elev,
                            resumesAfterPause = resumes
                        ),
                        rawSamples,
                        mergingRepeats = false
                    )
                }
            }

            val elevation = RouteElevationSummary(
                lowMeters = accumulator.minimumMeters,
                highMeters = accumulator.maximumMeters,
                gainMeters = if (accumulator.hasChange) accumulator.gainMeters else null,
                lossMeters = if (accumulator.hasChange) accumulator.lossMeters else null
            )
            return RouteProfile(
                coordinates = coordinates,
                distances = distances,
                elevationSeries = ElevationSampleSeries(
                    plotted = downsampleForDrawing(rawSamples),
                    raw = rawSamples
                ),
                pauseDistances = pauseDistances,
                trailRuns = runs,
                elevation = elevation,
                segments = buildSegmentSummaries(route, runs),
                boundingBox = GeoBoundingBox.from(coordinates)
            )
        }

        private fun buildSegmentSummaries(route: List<RouteCoordinate>, runs: TrailRuns): List<RouteSegmentSummary> =
            runs.pieces.mapIndexed {
                    segmentIdx,
                    range
                ->
                val slice = route.subList(range.first, range.last + 1)
                val distance = RouteGeometry.routeLengthMeters(slice)
                val elevAcc = ElevationAccumulator()
                for (pt in slice) {
                    elevAcc.record(pt.elevationMeters)
                }
                RouteSegmentSummary(
                    index = segmentIdx,
                    distanceMeters = distance,
                    elevationGainMeters = if (elevAcc.hasChange) elevAcc.gainMeters else null,
                    elevationLossMeters = if (elevAcc.hasChange) elevAcc.lossMeters else null,
                    pointCount = slice.size
                )
            }

        private fun appendSample(
            sample: ElevationSample,
            series: MutableList<ElevationSample>,
            mergingRepeats: Boolean
        ) {
            val last = series.lastOrNull()
            if (last == null || sample.distanceMeters > last.distanceMeters) {
                series.add(sample)
                return
            }
            if (sample.resumesAfterPause && !last.resumesAfterPause) {
                series.add(sample)
            } else if (last.resumesAfterPause || sample.resumesAfterPause || mergingRepeats) {
                series[series.lastIndex] = ElevationSample(
                    distanceMeters = sample.distanceMeters,
                    elevationMeters = sample.elevationMeters,
                    resumesAfterPause = last.resumesAfterPause || sample.resumesAfterPause
                )
            } else {
                series.add(sample)
            }
        }

        private fun downsampleForDrawing(samples: List<ElevationSample>): List<ElevationSample> {
            val bucketCount = (PLOTTED_SAMPLE_BUDGET - ENDPOINT_RESERVE) / BUCKET_SAMPLE_COUNT
            if (samples.size <= PLOTTED_SAMPLE_BUDGET || bucketCount <= 0) return samples

            val lastIndex = samples.lastIndex
            val interiorCount = lastIndex - 1
            val picked = ArrayList<Int>(PLOTTED_SAMPLE_BUDGET)
            picked.add(0)

            for (bucket in 0 until bucketCount) {
                val start = 1 + interiorCount * bucket / bucketCount
                val end = 1 + interiorCount * (bucket + 1) / bucketCount
                if (start >= end) continue

                var lowest = start
                var highest = start
                for (index in start until end) {
                    if (samples[index].elevationMeters < samples[lowest].elevationMeters) lowest = index
                    if (samples[index].elevationMeters > samples[highest].elevationMeters) highest = index
                }
                if (lowest == highest) {
                    picked.add(lowest)
                } else {
                    picked.add(minOf(lowest, highest))
                    picked.add(maxOf(lowest, highest))
                }
            }
            picked.add(lastIndex)

            val plotted = ArrayList<ElevationSample>(picked.size)
            var previousIndex = -1
            for (index in picked) {
                val sample = samples[index]
                val resumes = ((previousIndex + 1)..index).any { samples[it].resumesAfterPause }
                previousIndex = index
                appendSample(
                    sample.copy(resumesAfterPause = resumes),
                    plotted,
                    mergingRepeats = true
                )
            }
            return plotted
        }
    }
}
