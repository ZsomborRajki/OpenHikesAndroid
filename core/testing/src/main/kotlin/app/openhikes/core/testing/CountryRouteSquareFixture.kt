package app.openhikes.core.testing

import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.RouteNetwork

/**
 * A hiking-routes overview square as crowded as the one over southern Germany (46 to 50° N, 8 to
 * 12° E), the densest a map zoomed out over a country asks for: [WAY_COUNT] ways of two points, five
 * of them end to end in each of [LINE_COUNT] lines, and 9,000 routes. As there, four lines in ten
 * are shorter than a pixel at zoom 6.
 */
object CountryRouteSquareFixture {
    const val LINE_COUNT = 21_904
    const val WAY_COUNT = 109_520
    private const val WAYS_PER_LINE = 5
    private const val LINES_PER_ROW = 148
    private const val ROUTE_COUNT = 9_000
    private const val UNITS_PER_DEGREE = 10_000

    /** How far apart lines start, so that a square's worth of them fills its 4°. */
    private const val LINE_SPACING = 270
    private const val LONG_STEP = 45
    private const val SHORT_STEP = 4
    private const val SHORT_LINES_IN_TEN = 4
    private const val TEN = 10
    private const val INTERNATIONAL_EVERY = 4

    /** The square whose southwest corner is at ([south], [west]), in whole degrees. */
    fun square(south: Int, west: Int): RouteSquareFile {
        val ways = ArrayList<RouteSquareFile.Line>(WAY_COUNT)
        // Every line's first way, then every line's second: in no walking order, as OpenStreetMap has them.
        for (way in 0 until WAYS_PER_LINE) {
            for (line in 0 until LINE_COUNT) {
                val step = if (line % TEN < SHORT_LINES_IN_TEN) SHORT_STEP else LONG_STEP
                val latitude = south * UNITS_PER_DEGREE + (line / LINES_PER_ROW) * LINE_SPACING
                val longitude = west * UNITS_PER_DEGREE + (line % LINES_PER_ROW) * LINE_SPACING
                val route = line % ROUTE_COUNT
                ways += RouteSquareFile.Line(
                    network = if (isInternational(route)) RouteNetwork.INTERNATIONAL else RouteNetwork.NATIONAL,
                    routes = listOf(route, (route + 1) % ROUTE_COUNT),
                    points = listOf(
                        RouteSquareFile.Point(latitude + way * step, longitude + way * step),
                        RouteSquareFile.Point(latitude + (way + 1) * step, longitude + (way + 1) * step)
                    )
                )
            }
        }
        return RouteSquareFile(coordinateScale = UNITS_PER_DEGREE, routes = routes, lines = ways)
    }

    private val routes = List(ROUTE_COUNT) { index ->
        val network = if (isInternational(index)) "iwn" else "nwn"
        RouteSquareFile.Route(id = index + 1L, tags = mapOf("network" to network, "ref" to "${index % LINES_PER_ROW}"))
    }

    private fun isInternational(route: Int): Boolean = route % INTERNATIONAL_EVERY == 0
}
