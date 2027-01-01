package app.openhikes.core.model

import java.util.PriorityQueue

/**
 * Whether a place belongs among the place kinds a hiker has switched on. A place drawn as no
 * known symbol is kept, as every search screen's own visibility filter keeps one.
 */
fun TrailPoint.isShownAmong(symbols: Set<TrailPlaceSymbol>): Boolean = symbolKind?.let { it in symbols } ?: true

/**
 * This place as the first of its [TrailPoint.kinds] that is in [symbols], or `null` where none is. One
 * whose tags were not read goes by the kind it has, as in [isShownAmong].
 */
fun TrailPoint.drawnAmong(symbols: Set<TrailPlaceSymbol>): TrailPoint? {
    if (kinds.isEmpty()) return takeIf { isShownAmong(symbols) }
    val kind = kinds.firstOrNull { it in symbols }
    return if (kind == null || kind == symbolKind) takeIf { kind != null } else copy(symbol = kind.rawValue)
}

/**
 * What a refused place search draws instead: the places this device already holds, from a
 * downloaded area's or the kept place squares and from the Overpass disk cache, of the kinds
 * switched on, nearest the area's center.
 *
 * **Of the kinds asked for, before the limit is spent.** A square holds every kind, so read of
 * all of them, the car parks nearest the middle of a dense valley take the whole stand-in from a
 * summit further out, and a screen with parking switched off then filters them all away and draws
 * nothing under its offline notice. Each source is filtered and cut to the limit on its own
 * ([NearestTrailPoints]), then [merged] keeps each OpenStreetMap element once, from its square.
 */
object CachedPlaceStandIn {
    /**
     * The [limit] places of [kept] and [stored] nearest [center] that are shown among [symbols],
     * each OpenStreetMap element once (the first of [kept] wins), and every place with no element.
     */
    fun merged(
        kept: List<TrailPoint>,
        stored: List<TrailPoint>,
        center: GeoCoordinate,
        symbols: Set<TrailPlaceSymbol>,
        limit: Int
    ): List<TrailPoint> {
        val nearest = NearestTrailPoints(center, limit)
        val seen = HashSet<String>()
        for (place in kept.asSequence() + stored.asSequence()) {
            val key = place.osm?.elementKey
            if (place.isShownAmong(symbols) && (key == null || seen.add(key))) {
                nearest.offer(place)
            }
        }
        return nearest.nearestFirst()
    }
}

/**
 * Keeps the [limit] places nearest [center] while being offered any number of them, in memory
 * bounded by [limit] rather than by how many a dense area holds.
 *
 * The answer equals a stable `sortedBy { distance }.take(limit)` of everything offered: among
 * places at the same distance, the one offered first stays.
 */
class NearestTrailPoints(private val center: GeoCoordinate, private val limit: Int) {
    private class Ranked(val place: TrailPoint, val distance: Double, val order: Long)

    // Farthest (then latest offered) first, so the head is the one to give up.
    private val heap = PriorityQueue<Ranked>(
        compareByDescending<Ranked> { it.distance }.thenByDescending { it.order }
    )
    private var offered = 0L

    /**
     * The distance of [coordinate] from the center when a place there would be kept, or `null` when
     * the [limit] nearer ones already fill it, so a caller can skip decoding the place at all.
     */
    fun distanceIfKept(coordinate: GeoCoordinate): Double? {
        if (limit <= 0) return null
        val distance = RouteGeometry.distanceMeters(center, coordinate)
        val farthest = heap.peek()
        return distance.takeIf { heap.size < limit || farthest == null || it < farthest.distance }
    }

    fun offer(place: TrailPoint) {
        val distance = distanceIfKept(place.coordinate) ?: return
        offer(place, distance)
    }

    fun offer(place: TrailPoint, distance: Double) {
        if (limit <= 0) return
        heap.add(Ranked(place, distance, offered++))
        if (heap.size > limit) heap.poll()
    }

    fun nearestFirst(): List<TrailPoint> = heap.sortedWith(compareBy<Ranked> { it.distance }.thenBy { it.order })
        .map { it.place }
}
