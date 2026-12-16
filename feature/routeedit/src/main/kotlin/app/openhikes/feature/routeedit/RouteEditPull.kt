package app.openhikes.feature.routeedit

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LineForks
import app.openhikes.core.model.RouteTrimLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Where a stretch pulled on the map begins and ends.
 *
 * ## Bounded by the trail forks either side
 *
 * A pull redraws the line from the fork before the spot it is grabbed at to the fork after, as the
 * line could only have gone another way at a fork: a straight fork bounds it as well as a turning
 * one, and a bend with no other path at it does not. Forks come from the trail graph
 * ([LineForks]), each time the line passes one, so an out-and-back or a loop through the same fork
 * has a bound on each pass.
 *
 * ## Where the graph was not read
 *
 * With no graph at all, or on the stretches of line whose regions could not be read, a pull is
 * bounded as before there was one: by a clear bend in the line within reach, else by the map's
 * reach at its zoom. A fork beyond unread ground is held to that reach, as a fork nearer the spot
 * could be missing from it.
 *
 * Whatever bounds it, a pull stays inside what the cuts keep and the walked run it was grabbed on:
 * it never crosses a pause or a `<trkseg>` break.
 */
internal object RouteEditPull {
    private const val TAP_TO_REACH_RATIO = 0.45
    private const val MIN_PULL_TAP_METERS = 40.0

    fun begin(
        line: RouteTrimLine,
        coordinate: GeoCoordinate,
        reachMeters: Double,
        keptRange: ClosedFloatingPointRange<Double>,
        junctionMeters: List<Double>,
        ground: RouteEditSession.StepGround,
        forks: LineForks? = null
    ): RouteEditSession.PullState? {
        val tapToleranceMeters = max(reachMeters * TAP_TO_REACH_RATIO, MIN_PULL_TAP_METERS)
        val hit = line.walkedHitAt(
            coordinate = coordinate,
            withinReachMeters = tapToleranceMeters,
            keptRange = keptRange
        )
        val bounds = hit?.let {
            bounds(
                line = line,
                aroundMeters = it.distanceMeters,
                reachMeters = reachMeters,
                keptRange = keptRange,
                junctionMeters = junctionMeters,
                runDistanceRange = it.runDistanceRange,
                forks = forks
            )
        }
        val cover = if (hit != null && bounds != null) {
            line.coordinatesBetween(bounds.start, bounds.endInclusive, withinRun = hit.runIndexRange)
        } else {
            emptyList()
        }
        return if (bounds != null && cover.size >= 2) {
            RouteEditSession.PullState(
                stretchStartMeters = bounds.start,
                stretchEndMeters = bounds.endInclusive,
                ground = ground,
                coverCoordinates = cover,
                currentVia = coordinate
            )
        } else {
            null
        }
    }

    /**
     * @param junctionMeters bends in the line, which bound a pull where [forks] has no word.
     * @param forks the forks the line passes, or `null` where no trail graph could be read.
     */
    fun bounds(
        line: RouteTrimLine,
        aroundMeters: Double,
        reachMeters: Double,
        keptRange: ClosedFloatingPointRange<Double>,
        junctionMeters: List<Double>,
        runDistanceRange: ClosedFloatingPointRange<Double>? = null,
        forks: LineForks? = null
    ): ClosedFloatingPointRange<Double>? {
        val usable = usableRunRange(line, aroundMeters, reachMeters, keptRange, runDistanceRange) ?: return null
        val margin = RouteEditSession.MINIMUM_STRETCH_METERS / 2.0
        val effectiveReach = max(reachMeters, margin)
        val lower = max(
            sideBound(aroundMeters, -effectiveReach, junctionMeters, forks),
            usable.start
        )
        val upper = min(
            sideBound(aroundMeters, effectiveReach, junctionMeters, forks),
            usable.endInclusive
        )
        return if (upper - lower >= RouteEditSession.MINIMUM_STRETCH_METERS) lower..upper else null
    }

    /** The bound on one side of [aroundMeters]: the side [signedReach] points to. */
    private fun sideBound(
        aroundMeters: Double,
        signedReach: Double,
        bendMeters: List<Double>,
        forks: LineForks?
    ): Double {
        val reachEdge = aroundMeters + signedReach
        val towardsEnd = signedReach > 0.0
        val bend = nearestAnchor(
            meters = if (forks == null) bendMeters else bendMeters.filter(forks::isUncovered),
            aroundMeters = aroundMeters,
            towardsEnd = towardsEnd
        )
        val fork = forks?.let { nearestAnchor(it.forkMeters, aroundMeters, towardsEnd) }
        return when {
            forks == null || fork == null -> bend ?: reachEdge
            bend != null && abs(bend - aroundMeters) <= abs(fork - aroundMeters) -> bend
            !forks.hasUncoveredBetween(aroundMeters, fork) -> fork
            towardsEnd -> min(fork, reachEdge)
            else -> max(fork, reachEdge)
        }
    }

    /** The first of [meters] past the grab margin on one side, within [RouteEditSession.MAXIMUM_PULL_METERS]. */
    private fun nearestAnchor(meters: List<Double>, aroundMeters: Double, towardsEnd: Boolean): Double? {
        val margin = RouteEditSession.MINIMUM_STRETCH_METERS / 2.0
        return if (towardsEnd) {
            meters.firstOrNull {
                it >= aroundMeters + margin && it - aroundMeters <= RouteEditSession.MAXIMUM_PULL_METERS
            }
        } else {
            meters.lastOrNull {
                it <= aroundMeters - margin && aroundMeters - it <= RouteEditSession.MAXIMUM_PULL_METERS
            }
        }
    }

    private fun usableRunRange(
        line: RouteTrimLine,
        aroundMeters: Double,
        reachMeters: Double,
        keptRange: ClosedFloatingPointRange<Double>,
        runDistanceRange: ClosedFloatingPointRange<Double>?
    ): ClosedFloatingPointRange<Double>? {
        val margin = RouteEditSession.MINIMUM_STRETCH_METERS / 2.0
        val validPoint = aroundMeters.isFinite() &&
            reachMeters.isFinite() &&
            aroundMeters > keptRange.start + margin &&
            aroundMeters < keptRange.endInclusive - margin
        val runRange = if (validPoint) runDistanceRange ?: runRangeContaining(line, aroundMeters) else null
        return if (runRange == null) {
            null
        } else {
            val usableStart = max(keptRange.start, runRange.start)
            val usableEnd = min(keptRange.endInclusive, runRange.endInclusive)
            val hasLine = usableEnd - usableStart >= RouteEditSession.MINIMUM_STRETCH_METERS
            if (hasLine && aroundMeters in usableStart..usableEnd) usableStart..usableEnd else null
        }
    }

    private fun runRangeContaining(line: RouteTrimLine, aroundMeters: Double): ClosedFloatingPointRange<Double>? {
        for (run in line.profile.trailRuns.walkedRuns) {
            val runStart = line.distances[run.first]
            val runEnd = line.distances[run.last]
            if (aroundMeters > runStart && aroundMeters < runEnd) {
                return runStart..runEnd
            }
        }
        return null
    }
}
