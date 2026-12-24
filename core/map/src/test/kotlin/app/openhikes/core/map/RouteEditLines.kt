package app.openhikes.core.map

import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimSpan
import org.maplibre.spatialk.geojson.Position

/** A walk due north with a pause before every run but the first, no run on the longitude of the one before. */
internal fun lineOfRuns(vararg pointCounts: Int, stepDegrees: Double = 0.0002): RouteProfile {
    var latitude = 47.0
    val route = pointCounts.flatMapIndexed { run, points ->
        List(points) { index ->
            latitude += stepDegrees
            RouteCoordinate(
                latitude = latitude,
                longitude = 12.0 + run % 1_000 * 0.01,
                boundary = if (run > 0 && index == 0) RouteBoundary.PAUSED else null
            )
        }
    }
    return RouteProfile.from(route)
}

internal fun RouteProfile.keptBetween(start: Double, end: Double): RouteTrimSpan =
    requireNotNull(RouteTrim.span(this, start, end))

internal val RouteEditBlock.keptLines: List<List<Position>>
    get() = lines(RouteEditRole.KEPT) + lines(RouteEditRole.KEPT_WITHOUT_ARROWS)

internal val RouteEditBlock.cutLines: List<List<Position>>
    get() = lines(RouteEditRole.CUT)
