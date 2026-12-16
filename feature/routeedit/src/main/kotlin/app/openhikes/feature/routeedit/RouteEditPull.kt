package app.openhikes.feature.routeedit

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteTrimLine
import kotlin.math.max
import kotlin.math.min

internal object RouteEditPull {
    private const val TAP_TO_REACH_RATIO = 0.45
    private const val MIN_PULL_TAP_METERS = 40.0

    fun begin(
        line: RouteTrimLine,
        coordinate: GeoCoordinate,
        reachMeters: Double,
        keptRange: ClosedFloatingPointRange<Double>,
        junctionMeters: List<Double>,
        ground: RouteEditSession.StepGround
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
                runDistanceRange = it.runDistanceRange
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

    fun bounds(
        line: RouteTrimLine,
        aroundMeters: Double,
        reachMeters: Double,
        keptRange: ClosedFloatingPointRange<Double>,
        junctionMeters: List<Double>,
        runDistanceRange: ClosedFloatingPointRange<Double>? = null
    ): ClosedFloatingPointRange<Double>? {
        val usable = usableRunRange(line, aroundMeters, reachMeters, keptRange, runDistanceRange) ?: return null
        val margin = RouteEditSession.MINIMUM_STRETCH_METERS / 2.0
        val before = junctionMeters.lastOrNull {
            it <= aroundMeters - margin && aroundMeters - it <= RouteEditSession.MAXIMUM_PULL_METERS
        }
        val after = junctionMeters.firstOrNull {
            it >= aroundMeters + margin && it - aroundMeters <= RouteEditSession.MAXIMUM_PULL_METERS
        }
        val effectiveReach = max(reachMeters, margin)
        val lower = max(before ?: (aroundMeters - effectiveReach), usable.start)
        val upper = min(after ?: (aroundMeters + effectiveReach), usable.endInclusive)
        return if (upper - lower >= RouteEditSession.MINIMUM_STRETCH_METERS) lower..upper else null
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
