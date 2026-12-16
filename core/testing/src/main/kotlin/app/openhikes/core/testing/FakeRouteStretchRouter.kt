package app.openhikes.core.testing

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LineForks
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteStretchRouter
import app.openhikes.core.model.RoutedStretchWay

/**
 * Deterministic pure-JVM [RouteStretchRouter] fake for route-editing tests.
 */
class FakeRouteStretchRouter(
    override var supportsMappedRouting: Boolean = true,
    var handler: suspend (from: GeoCoordinate, to: GeoCoordinate, through: GeoCoordinate?) -> RoutedStretchWay? =
        { from, to, through ->
            val points = buildList {
                add(from)
                if (through != null) add(through)
                add(to)
            }
            RoutedStretchWay(coordinates = points, isMapped = false)
        }
) : RouteStretchRouter {
    /** Answers [forksAlong]: no trail graph unless a test gives one. */
    var forksHandler: suspend (profile: RouteProfile) -> LineForks? = { null }

    val requests: MutableList<Triple<GeoCoordinate, GeoCoordinate, GeoCoordinate?>> = mutableListOf()

    /** The lines whose forks were asked for, in order. */
    val forkRequests: MutableList<RouteProfile> = mutableListOf()

    override suspend fun forksAlong(profile: RouteProfile): LineForks? {
        forkRequests.add(profile)
        return forksHandler(profile)
    }

    override suspend fun routeWay(from: GeoCoordinate, to: GeoCoordinate, through: GeoCoordinate?): RoutedStretchWay? {
        requests.add(Triple(from, to, through))
        return handler(from, to, through)
    }
}
