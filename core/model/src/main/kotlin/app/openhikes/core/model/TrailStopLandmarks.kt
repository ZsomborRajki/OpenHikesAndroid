package app.openhikes.core.model

/**
 * What the trail graph says is under a Trail Maker stop.
 *
 * Three answers rather than a name or none, because *no named way runs here* and *the graph for
 * this ground is not on the device yet* are different news: the first is final, and the second is
 * worth asking again once a leg routed to the stop has brought the graph.
 */
sealed interface TrailStopTrail {
    /** The path the stop is on, or the hiking route that path belongs to. */
    data class Named(val name: String) : TrailStopTrail

    /** The graph was read, and no named way runs here. */
    data object Unnamed : TrailStopTrail

    /** The graph for this ground is not on the device, so nothing is known yet. */
    data object Unread : TrailStopTrail
}

/**
 * How a stop nobody named is called from the app's own map data: the named place standing beside
 * it, or the path it is on.
 *
 * A place beats an address because a hut, a saddle, or a spring names a spot on a hillside better
 * than the postcode a kilometre down the valley does; see `TrailStopNamer` for the whole order.
 */
object TrailStopLandmarks {
    /**
     * How far a place may stand from a stop and still name it: near enough that a hiker at the stop
     * would say they were *at* it. Much tighter than the kilometre an address may stand, because
     * this names a neighbour rather than an address.
     */
    const val PLACE_REACH_METERS: Double = 150.0

    /**
     * How far a stop may stand from a mapped way and be on it. A stop is put down by a thumb and a
     * routed leg ends on the way itself, so this is slack for the press rather than for the map.
     */
    const val TRAIL_REACH_METERS: Double = 30.0

    /**
     * The name of the nearest named place within [PLACE_REACH_METERS] of [coordinate]. A place with
     * no name of its own is passed over rather than called by its kind: *Spring* would name every
     * stop near a spring alike. Two places equally near are told apart by name, so the answer does
     * not hang on the order a square lists them in.
     */
    fun nearestPlaceName(places: List<TrailPoint>, coordinate: GeoCoordinate): String? = places
        .asSequence()
        .filter { it.name.isNotBlank() }
        .map { it.name.trim() to RouteGeometry.distanceMeters(coordinate, it.coordinate) }
        .filter { (_, meters) -> meters <= PLACE_REACH_METERS }
        .minWithOrNull(compareBy<Pair<String, Double>> { it.second }.thenBy { it.first })
        ?.first

    /**
     * The name of the nearest named way within [TRAIL_REACH_METERS] of [coordinate]: the hiking
     * route it belongs to where it has one, and its own name otherwise.
     *
     * A plain walk of the graph's edges: it runs once for a stop, off the main thread, and an index
     * built for one question would cost more than the question.
     */
    fun trailName(graph: TrailGraph, coordinate: GeoCoordinate): String? {
        val nodes = HashMap<Long, TrailGraphNode>(graph.nodes.size)
        for (node in graph.nodes) nodes[node.id] = node
        var bestName: String? = null
        var bestMeters = Double.POSITIVE_INFINITY
        for (edge in graph.edges) {
            val name = edge.displayName?.trim()?.takeIf { it.isNotEmpty() }
            val from = nodes[edge.fromNodeId]
            val to = nodes[edge.toNodeId]
            if (name != null && from != null && to != null) {
                val meters = RouteGeometry.project(coordinate, from.coordinate, to.coordinate).offRouteMeters
                if (meters <= TRAIL_REACH_METERS && meters < bestMeters) {
                    bestName = name
                    bestMeters = meters
                }
            }
        }
        return bestName
    }
}
