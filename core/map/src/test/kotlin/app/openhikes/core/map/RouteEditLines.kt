package app.openhikes.core.map

import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimSpan

/** A walk due north with a pause before every run but the first, each run on a longitude of its own. */
internal fun lineOfRuns(vararg pointCounts: Int, stepDegrees: Double = 0.0002): RouteProfile {
    var latitude = 47.0
    val route = pointCounts.flatMapIndexed { run, points ->
        List(points) { index ->
            latitude += stepDegrees
            RouteCoordinate(
                latitude = latitude,
                longitude = 12.0 + run * 0.01,
                boundary = if (run > 0 && index == 0) RouteBoundary.PAUSED else null
            )
        }
    }
    return RouteProfile.from(route)
}

internal fun RouteProfile.keptBetween(start: Double, end: Double): RouteTrimSpan =
    requireNotNull(RouteTrim.span(this, start, end))
