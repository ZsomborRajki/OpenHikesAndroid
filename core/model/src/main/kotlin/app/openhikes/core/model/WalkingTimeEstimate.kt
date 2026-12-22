package app.openhikes.core.model

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Ascent and descent totals over a slice or directed coverage of a [RouteProfile].
 */
data class RouteClimb(val gainMeters: Double, val lossMeters: Double) {
    fun reversed(): RouteClimb = RouteClimb(gainMeters = lossMeters, lossMeters = gainMeters)
}

/**
 * Elevation gain and loss between [fromMeters] and [toMeters] along this route,
 * respecting pause boundaries so gaps never count as climb.
 */
fun RouteProfile.climb(fromMeters: Double, toMeters: Double): RouteClimb? {
    val start = fromMeters.coerceAtLeast(0.0)
    val end = toMeters.coerceAtMost(totalDistanceMeters)
    if (rawElevationSamples.size < 2 || end <= start) return null
    val accumulator = ElevationAccumulator()
    rawElevationSamples
        .asSequence()
        .filter { it.distanceMeters >= start }
        .takeWhile { it.distanceMeters <= end }
        .forEach { sample ->
            if (sample.resumesAfterPause) accumulator.endRun()
            accumulator.record(sample.elevationMeters)
        }
    return if (accumulator.hasChange) {
        RouteClimb(gainMeters = accumulator.gainMeters, lossMeters = accumulator.lossMeters)
    } else {
        null
    }
}

/**
 * Directed elevation gain and loss accrued across [coverage], counting each stretch in the
 * direction it was actually walked.
 */
fun RouteProfile.climb(coverage: TrailWalkCoverage): RouteClimb? {
    var totalGain = 0.0
    var totalLoss = 0.0
    var hasAny = false
    for (range in coverage.walkedTowardsEnd) {
        climb(range.start, range.endInclusive)?.let { slice ->
            totalGain += slice.gainMeters
            totalLoss += slice.lossMeters
            hasAny = true
        }
    }
    for (range in coverage.walkedTowardsStart) {
        climb(range.start, range.endInclusive)?.reversed()?.let { slice ->
            totalGain += slice.gainMeters
            totalLoss += slice.lossMeters
            hasAny = true
        }
    }
    return if (hasAny) RouteClimb(gainMeters = totalGain, lossMeters = totalLoss) else null
}

/**
 * How far from a point, along the route, a stretch that begins or ends on it may read. The same line
 * measured on another device or by the iOS app, as a restored walk's was, can differ in the last digits
 * of its sum of legs; this is far more than that and no distance on the ground.
 */
private const val ON_THE_POINT_METERS = 1e-6

/**
 * The greatest height on the points [stretches] cover, or `null` when none of those points has one.
 * [route] is the route this profile was built from, and [stretches] are in order along it and apart, as
 * [TrailWalkCoverage.ranges] gives them, so that runs and stretches are gone through once together.
 *
 * A point's height, never one between two points: a record is a height the walk passed. And a height
 * on the side of a pause that was walked: the point the line stopped on and the one it resumed on
 * stand at one distance, so a stretch reaches the points of a run ([TrailRuns.walkedRuns]) only when
 * it covers some of that run. A run that is all on one spot has nothing to cover, and is reached by a
 * stretch that goes on past it on both sides. A lone point between two pauses is on no run: nothing is
 * matched to or from it, so a walk across its join never reached its height.
 *
 * Every point on the spot where a stretch begins or ends counts, where iOS counts one of them: a walk
 * of the whole trail then reached the highest point its graph names ([RouteProfile.elevation]), also
 * when two heights were read at the trailhead.
 */
fun RouteProfile.highestMeters(
    route: List<RouteCoordinate>,
    stretches: List<ClosedFloatingPointRange<Double>>
): Double? {
    if (elevation.highMeters == null) return null
    val runs = trailRuns.walkedRuns
    var highest: Double? = null
    var run = 0
    var next = 0
    while (run < runs.size && next < stretches.size) {
        val stretch = stretches[next]
        for (index in pointsReached(runs[run], stretch)) {
            val height = route[index].elevationMeters?.takeIf { it.isFinite() }
            if (height != null) highest = max(highest ?: height, height)
        }
        // Whichever ends first has nothing in common with what follows the other.
        if (distances[runs[run].last] < stretch.endInclusive) run++ else next++
    }
    return highest
}

private fun RouteProfile.pointsReached(run: IntRange, stretch: ClosedFloatingPointRange<Double>): IntRange {
    val runStart = distances[run.first]
    val runEnd = distances[run.last]
    val start = max(stretch.start, runStart)
    val end = min(stretch.endInclusive, runEnd)
    val isReached = if (runEnd - runStart <= ON_THE_POINT_METERS) {
        runStart - stretch.start > ON_THE_POINT_METERS && stretch.endInclusive - runEnd > ON_THE_POINT_METERS
    } else {
        end - start > ON_THE_POINT_METERS
    }
    if (!isReached) return IntRange.EMPTY
    return firstPointPast(start - ON_THE_POINT_METERS, run) until firstPointPast(end + ON_THE_POINT_METERS, run)
}

/** The first of [run]'s points that lies past [meters], or the index after its last when none does. */
private fun RouteProfile.firstPointPast(meters: Double, run: IntRange): Int =
    distances.binarySearch(fromIndex = run.first, toIndex = run.last + 1) { if (it > meters) 1 else -1 }.inv()

/**
 * Extracts polyline coordinate runs covering [ranges] along the route, splitting cleanly
 * across pause boundaries so highlighted covered stretches never bridge pauses.
 */
fun RouteProfile.coveredPolylineSegments(ranges: List<ClosedFloatingPointRange<Double>>): List<List<GeoCoordinate>> {
    if (coordinates.size < 2 || ranges.isEmpty()) return emptyList()
    val result = ArrayList<List<GeoCoordinate>>()
    for (range in ranges) {
        val startDist = range.start.coerceIn(0.0, totalDistanceMeters)
        val endDist = range.endInclusive.coerceIn(0.0, totalDistanceMeters)
        if (endDist > startDist) {
            extractRangePolylines(startDist, endDist, result)
        }
    }
    return result
}

private fun RouteProfile.extractRangePolylines(
    startDist: Double,
    endDist: Double,
    target: MutableList<List<GeoCoordinate>>
) {
    val current = ArrayList<GeoCoordinate>()
    for (index in 0 until coordinates.lastIndex) {
        if (pausedSegments.contains(index)) {
            if (current.size >= 2) target.add(current.toList())
            current.clear()
        } else {
            appendClippedSegment(index, startDist, endDist, current)
        }
    }
    if (current.size >= 2) target.add(current.toList())
}

private fun RouteProfile.appendClippedSegment(
    index: Int,
    startDist: Double,
    endDist: Double,
    current: MutableList<GeoCoordinate>
) {
    val segStart = distances[index]
    val segEnd = distances[index + 1]
    if (segEnd <= startDist || segStart >= endDist || segEnd <= segStart) return
    val clipStart = maxOf(segStart, startDist)
    val clipEnd = minOf(segEnd, endDist)
    val span = segEnd - segStart
    val pStart = RouteGeometry.interpolate(
        coordinates[index],
        coordinates[index + 1],
        (clipStart - segStart) / span
    )
    val pEnd = RouteGeometry.interpolate(
        coordinates[index],
        coordinates[index + 1],
        (clipEnd - segStart) / span
    )
    if (current.isEmpty() || current.last() != pStart) {
        current.add(pStart)
    }
    current.add(pEnd)
}

/**
 * DIN 33466 mountain hiking time estimate (4 km/h flat, 300 m/h ascent, 500 m/h descent).
 * The larger of horizontal and vertical times counts in full and the smaller counts at half.
 */
object WalkingTimeEstimate {
    const val FLAT_METERS_PER_HOUR = 4_000.0
    const val ASCENT_METERS_PER_HOUR = 300.0
    const val DESCENT_METERS_PER_HOUR = 500.0
    private const val SECONDS_PER_HOUR = 3_600.0
    private const val HALF_FACTOR = 2.0

    fun seconds(distanceMeters: Double, ascentMeters: Double, descentMeters: Double): Double {
        val horizontal = sanitized(distanceMeters) / FLAT_METERS_PER_HOUR
        val vertical = sanitized(ascentMeters) / ASCENT_METERS_PER_HOUR +
            sanitized(descentMeters) / DESCENT_METERS_PER_HOUR
        val hours = max(horizontal, vertical) + min(horizontal, vertical) / HALF_FACTOR
        return hours * SECONDS_PER_HOUR
    }

    private fun sanitized(value: Double): Double = if (value.isFinite()) max(0.0, value) else 0.0
}

/**
 * Remaining distance, time-left estimate, and midway point ahead for an active trail walk.
 *
 * Uses DIN 33466 signposts scaled by the hiker's own pace once calibrated (>= 1 km and >= 15 min),
 * clamped to 0.5x–2.0x to avoid erratic swings on short stretches.
 */
object WalkTimeLeft {
    const val CALIBRATION_METERS = 1_000.0
    const val CALIBRATION_SECONDS = 15.0 * 60.0
    const val MIN_PACE_FACTOR = 0.5
    const val MAX_PACE_FACTOR = 2.0
    private const val HALF_FACTOR = 2.0
    private const val SECONDS_PER_MINUTE = 60.0

    fun seconds(
        profile: RouteProfile,
        positionMeters: Double,
        coverage: TrailWalkCoverage,
        activeSeconds: Double
    ): Double? {
        val remainingMeters = metersAhead(
            positionMeters = positionMeters,
            coverage = coverage,
            routeMeters = profile.totalDistanceMeters
        )
        if (!remainingMeters.isFinite() || remainingMeters <= 0.0) return null
        val ahead = climbAhead(profile = profile, positionMeters = positionMeters, coverage = coverage)
        val pace = paceFactor(profile = profile, coverage = coverage, activeSeconds = activeSeconds)
        return if (ahead == null && pace == null) {
            null
        } else {
            signpostSeconds(remainingMeters, ahead) * (pace ?: 1.0)
        }
    }

    fun midwayAhead(positionMeters: Double, coverage: TrailWalkCoverage, routeMeters: Double): Double {
        val ahead = metersAhead(positionMeters, coverage, routeMeters)
        return if (isGoingToStart(positionMeters, coverage, routeMeters)) {
            positionMeters - ahead / HALF_FACTOR
        } else {
            positionMeters + ahead / HALF_FACTOR
        }
    }

    fun climbAhead(profile: RouteProfile, positionMeters: Double, coverage: TrailWalkCoverage): RouteClimb? =
        if (isGoingToStart(positionMeters, coverage, profile.totalDistanceMeters)) {
            profile.climb(fromMeters = 0.0, toMeters = positionMeters)?.reversed()
        } else {
            profile.climb(fromMeters = positionMeters, toMeters = profile.totalDistanceMeters)
        }

    fun metersAhead(positionMeters: Double, coverage: TrailWalkCoverage, routeMeters: Double): Double = max(
        0.0,
        if (isGoingToStart(positionMeters, coverage, routeMeters)) {
            positionMeters
        } else {
            routeMeters - positionMeters
        }
    )

    fun isGoingToStart(positionMeters: Double, coverage: TrailWalkCoverage, routeMeters: Double): Boolean =
        coverage.direction?.let { it == TrailWalkDirection.TOWARDS_START }
            ?: isReversed(positionMeters, coverage.ranges, routeMeters)

    fun paceFactor(profile: RouteProfile, coverage: TrailWalkCoverage, activeSeconds: Double): Double? {
        val walkedMeters = coverage.walkedMeters
        if (walkedMeters < CALIBRATION_METERS || activeSeconds < CALIBRATION_SECONDS) return null
        val expected = signpostSeconds(walkedMeters, profile.climb(coverage))
        return if (expected <= 0.0) {
            null
        } else {
            (activeSeconds / expected).coerceIn(MIN_PACE_FACTOR, MAX_PACE_FACTOR)
        }
    }

    fun isReversed(
        positionMeters: Double,
        coveredRanges: List<ClosedFloatingPointRange<Double>>,
        routeMeters: Double
    ): Boolean {
        var behind = 0.0
        var beyond = 0.0
        for (stretch in coveredRanges) {
            behind += max(0.0, min(stretch.endInclusive, positionMeters) - stretch.start)
            beyond += max(0.0, stretch.endInclusive - max(stretch.start, positionMeters))
        }
        return if (behind != beyond) {
            beyond > behind
        } else {
            positionMeters > routeMeters / HALF_FACTOR
        }
    }

    /**
     * The whole minutes a time left reads as, wherever it is shown: the estimate rounded up to the
     * minute, and never under one minute while there is any time left, as a planned route writes a
     * time still to come (iOS `WidgetFormat.timeLeft`). One rule, so the figure on the map and the
     * one on the hike's screen cannot disagree.
     */
    fun minutesLeft(estimateSeconds: Double): Int {
        val minutes = if (estimateSeconds.isFinite()) ceil(max(0.0, estimateSeconds) / SECONDS_PER_MINUTE) else 0.0
        return max(1, minutes.toInt())
    }

    private fun signpostSeconds(meters: Double, climb: RouteClimb?): Double = WalkingTimeEstimate.seconds(
        distanceMeters = meters,
        ascentMeters = climb?.gainMeters ?: 0.0,
        descentMeters = climb?.lossMeters ?: 0.0
    )
}
