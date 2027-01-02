package app.openhikes.core.model

import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * Travel mode of a Trail Maker drawing, governing pace estimation and routing behavior.
 *
 * Trail Maker offers only the modes it can route ([isOffered]): Hiking and Walking, over the
 * OpenHikes trail graph. Cycling and Driving are kept but not offered. The graph cannot route them
 * honestly (see [trailGraphNetwork]), and the app asks no outside directions service, which would
 * need an account or a key and would send a hiker's stops away. A drawing in a mode the hiker can
 * neither see nor change would be worse than none, so they are hidden rather than drawn as
 * straight lines.
 *
 * They come back once the routing squares carry what a bike and a car must obey: `oneway`,
 * `bicycle` and `motor_vehicle`. A network for them in [trailGraphNetwork] then offers them, with
 * the word and symbol each already has. Until then their names stay readable, so a drawing kept in
 * one of them before they were hidden still opens, in its [offeredMode].
 */
@Serializable
enum class TrailTravelMode(val id: String, val paceKmPerHour: Double) {
    HIKING(id = "hiking", paceKmPerHour = 4.0),
    WALKING(id = "walking", paceKmPerHour = 5.0),
    CYCLING(id = "cycling", paceKmPerHour = 15.0),
    DRIVING(id = "driving", paceKmPerHour = 50.0);

    val paceMetersPerSecond: Double
        get() = paceKmPerHour * METERS_PER_KILOMETER / SECONDS_PER_HOUR

    /**
     * The part of the OpenHikes trail graph this mode routes over, or `null` when the graph cannot
     * route it honestly.
     *
     * The graph's ways carry their `highway` class, name, SAC scale, visibility, surface and a
     * plain `access` tag, and leave out motorways and trunk roads. That is enough for a hike and
     * for a walk. It is not enough for a bike or a car: there is no `oneway`, `bicycle` or
     * `motor_vehicle` tag, so a route could ride a footway where bikes are banned or drive the
     * wrong way down a one-way street.
     */
    val trailGraphNetwork: TrailGraphIndex.Network?
        get() = when (this) {
            HIKING -> TrailGraphIndex.Network.WALKING
            WALKING -> TrailGraphIndex.Network.EASY_WALKING
            CYCLING, DRIVING -> null
        }

    /** Whether Trail Maker offers this mode: only one it can route, over its [trailGraphNetwork]. */
    val isOffered: Boolean
        get() = trailGraphNetwork != null

    /**
     * The mode a drawing in this mode is drawn in: itself when offered, and otherwise Walking, the
     * offered mode nearest to a ride or a drive, taking the shortest way along streets and easy
     * paths where a hike would take the trail. [TrailDraftEngine] reads every mode through this,
     * so no drawing is ever in a mode its selector does not show.
     */
    val offeredMode: TrailTravelMode
        get() = if (isOffered) this else WALKING

    companion object {
        /** The modes Trail Maker's selector shows, in its order. */
        val offered: List<TrailTravelMode> = entries.filter { it.isOffered }
        private const val METERS_PER_KILOMETER = 1_000.0
        private const val SECONDS_PER_HOUR = 3_600.0
    }
}

/**
 * One stop placed by the hiker in Trail Maker.
 *
 * [name] and [heightMeters] describe where the stop stands, so moving it forgets both. A draft
 * saved before stops carried a height decodes with none, and the height is asked for again.
 */
@Serializable
data class TrailWaypoint(
    val id: String = UUID.randomUUID().toString(),
    val latitude: Double,
    val longitude: Double,
    val name: String = "",
    val heightMeters: Double? = null
) {
    val coordinate: GeoCoordinate
        get() = GeoCoordinate(latitude = latitude, longitude = longitude)

    val routeCoordinate: RouteCoordinate
        get() = RouteCoordinate(latitude = latitude, longitude = longitude)

    companion object {
        fun at(coordinate: GeoCoordinate, name: String = "", id: String = UUID.randomUUID().toString()): TrailWaypoint =
            TrailWaypoint(
                id = id,
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                name = name
            )
    }
}

/**
 * Derived positional role of a stop along a route (never persisted separately from list order).
 */
sealed interface TrailStopRole {
    data object Start : TrailStopRole

    data class Stop(val number: Int) : TrailStopRole

    data object End : TrailStopRole

    companion object {
        /**
         * The last point of a route that returns to its start is a stop like the ones before it,
         * because the route does not end there.
         */
        fun of(waypointIndex: Int, count: Int, returnsToStart: Boolean = false): TrailStopRole = when {
            waypointIndex == 0 -> Start
            waypointIndex == count - 1 && !returnsToStart -> End
            else -> Stop(number = waypointIndex)
        }
    }
}

/**
 * Row model for the Trail Maker stop list: either an empty open field (Start/Destination) or a placed stop.
 */
sealed interface TrailStopSlot {
    val id: String
    val waypointIndex: Int?
    val stopId: String?

    data class Open(val role: TrailStopRole) : TrailStopSlot {
        override val id: String = if (role == TrailStopRole.Start) OPEN_START_ID else OPEN_END_ID
        override val waypointIndex: Int? = null
        override val stopId: String? = null
    }

    data class Point(override val waypointIndex: Int, override val stopId: String) : TrailStopSlot {
        override val id: String = stopId
    }

    companion object {
        const val OPEN_START_ID = "open-start"
        const val OPEN_END_ID = "open-end"

        fun rows(waypoints: List<TrailWaypoint>, startIsOpen: Boolean): List<TrailStopSlot> {
            val points = waypoints.mapIndexed { index, wp -> Point(index, wp.id) }
            return when (waypoints.size) {
                0 -> listOf(Open(TrailStopRole.Start), Open(TrailStopRole.End))
                1 -> if (startIsOpen) {
                    listOf(Open(TrailStopRole.Start)) + points
                } else {
                    points + listOf(Open(TrailStopRole.End))
                }
                else -> points
            }
        }
    }
}

/**
 * Geometric endpoints identifying one leg between two consecutive stops.
 */
@Serializable
data class TrailLegEnds(val start: GeoCoordinate, val end: GeoCoordinate) {
    val straightCoordinates: List<GeoCoordinate>
        get() = listOf(start, end)

    val straightDistanceMeters: Double
        get() = RouteGeometry.distanceMeters(start, end)

    companion object {
        fun between(from: TrailWaypoint, to: TrailWaypoint): TrailLegEnds =
            TrailLegEnds(start = from.coordinate, end = to.coordinate)
    }
}

/**
 * Settled reason why a leg could not follow a mapped path.
 */
enum class TrailLegGap {
    NO_PATH_BETWEEN,
    TOO_FAR_APART,
    ENDPOINT_OFF_NETWORK
}

/**
 * Transient provider refusal that can be retried via *Try Again*.
 */
enum class TrailLegOutage {
    OFFLINE,

    /** Nothing was asked, because Data Saver is on and the network is metered. */
    DATA_SAVER,
    RATE_LIMITED,
    UNAVAILABLE
}

/**
 * Resolution status of a single leg in a drawn trail.
 */
sealed interface TrailLegSnap {
    data object Freehand : TrailLegSnap

    data object Routing : TrailLegSnap

    data object Snapped : TrailLegSnap

    data class Unmapped(val gap: TrailLegGap) : TrailLegSnap

    data class Refused(val outage: TrailLegOutage) : TrailLegSnap

    val isRouting: Boolean
        get() = this is Routing

    val isRetryable: Boolean
        get() = this is Refused

    val isDegraded: Boolean
        get() = this is Unmapped || this is Refused

    val isWarning: Boolean
        get() = this is Refused || (this is Unmapped && gap == TrailLegGap.ENDPOINT_OFF_NETWORK)

    val offersWays: Boolean
        get() = this is Snapped || (this is Unmapped && gap == TrailLegGap.ENDPOINT_OFF_NETWORK)
}

/**
 * One candidate geometry for a leg (either the active path or a selectable grey alternative).
 */
data class TrailLegPath(
    val coordinates: List<GeoCoordinate>,
    val distanceMeters: Double,
    val travelTimeSeconds: Double? = null,
    val snap: TrailLegSnap? = null
)

/**
 * [arrivingAtId] distinguishes visits to the same pair of positions. Older drafts only
 * recorded the endpoints, so they open with their old choice on every matching leg.
 */
@Serializable
data class TrailLegChoice(
    val start: GeoCoordinate,
    val end: GeoCoordinate,
    val coordinates: List<GeoCoordinate>,
    val distanceMeters: Double,
    val travelTimeSeconds: Double? = null,
    val hasUncheckedAccess: Boolean = false,
    val arrivingAtId: String? = null
) {
    val ends: TrailLegEnds
        get() = TrailLegEnds(start, end)

    val way: TrailLegPath
        get() = TrailLegPath(coordinates, distanceMeters, travelTimeSeconds)

    companion object {
        fun fromLeg(leg: TrailLeg): TrailLegChoice = TrailLegChoice(
            start = leg.ends.start,
            end = leg.ends.end,
            coordinates = leg.coordinates,
            distanceMeters = leg.distanceMeters,
            travelTimeSeconds = leg.travelTimeSeconds,
            arrivingAtId = leg.id,
            hasUncheckedAccess = leg.snap == TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK)
        )
    }
}

/** Only a router answer shared by all visits to the same positions has no arrival id. */
internal data class TrailLegVisit(val ends: TrailLegEnds, val arrivingAtId: String?) {
    companion object {
        fun between(from: TrailWaypoint, to: TrailWaypoint) = TrailLegVisit(TrailLegEnds.between(from, to), to.id)
    }
}

internal val TrailLeg.visit get() = TrailLegVisit(ends, id)

/**
 * Resolved stretch running between two consecutive stops in [TrailDraftEngine].
 */
data class TrailLeg(
    val id: String,
    val ends: TrailLegEnds,
    val coordinates: List<GeoCoordinate>,
    val distanceMeters: Double,
    val snap: TrailLegSnap,
    val travelTimeSeconds: Double? = null,
    val alternatives: List<TrailLegPath> = emptyList()
) {
    val path: TrailLegPath
        get() = TrailLegPath(coordinates, distanceMeters, travelTimeSeconds)

    /** The leg as the router answered it. */
    internal fun along(route: TrailLegRoute): TrailLeg = copy(
        coordinates = route.coordinates,
        distanceMeters = route.distanceMeters,
        snap = route.snap,
        travelTimeSeconds = route.travelTimeSeconds,
        alternatives = route.alternatives
    )

    fun choosing(alternativeIndex: Int): TrailLeg? {
        if (alternativeIndex !in alternatives.indices) return null
        val taken = alternatives[alternativeIndex]
        val displaced = path.copy(snap = if (taken.snap != null) snap else null)
        val updatedAlts = alternatives.toMutableList()
        updatedAlts[alternativeIndex] = displaced
        return copy(
            coordinates = taken.coordinates,
            distanceMeters = taken.distanceMeters,
            travelTimeSeconds = taken.travelTimeSeconds,
            snap = taken.snap ?: snap,
            alternatives = updatedAlts
        )
    }

    fun taking(choice: TrailLegChoice): TrailLeg {
        val way = choice.way
        val matchIdx = alternatives.indexOfFirst { it.coordinates == way.coordinates }
        return when {
            way.coordinates == coordinates -> this
            matchIdx >= 0 -> choosing(matchIdx) ?: this
            else -> {
                val offered = (listOf(path) + alternatives).map { it.copy(snap = it.snap ?: snap) }
                copy(
                    coordinates = way.coordinates,
                    distanceMeters = way.distanceMeters,
                    travelTimeSeconds = way.travelTimeSeconds,
                    snap = if (choice.hasUncheckedAccess) {
                        TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK)
                    } else {
                        TrailLegSnap.Snapped
                    },
                    alternatives = offered
                )
            }
        }
    }

    companion object {
        fun straight(arrivingAtId: String, along: TrailLegEnds): TrailLeg = TrailLeg(
            id = arrivingAtId,
            ends = along,
            coordinates = along.straightCoordinates,
            distanceMeters = along.straightDistanceMeters,
            snap = TrailLegSnap.Freehand
        )

        fun flattened(legs: List<TrailLeg>): List<RouteCoordinate> {
            if (legs.isEmpty()) return emptyList()
            val out = ArrayList<RouteCoordinate>()
            legs.forEachIndexed { index, leg ->
                val slice = if (index == 0) leg.coordinates else leg.coordinates.drop(1)
                for (coord in slice) {
                    out.add(RouteCoordinate(latitude = coord.latitude, longitude = coord.longitude))
                }
            }
            return out
        }
    }
}

/**
 * Router answer for a single [TrailLegEnds].
 */
data class TrailLegRoute(
    val coordinates: List<GeoCoordinate>,
    val distanceMeters: Double,
    val snap: TrailLegSnap,
    val travelTimeSeconds: Double? = null,
    val alternatives: List<TrailLegPath> = emptyList()
) {
    companion object {
        fun straight(along: TrailLegEnds, snap: TrailLegSnap): TrailLegRoute = TrailLegRoute(
            coordinates = along.straightCoordinates,
            distanceMeters = along.straightDistanceMeters,
            snap = snap
        )
    }
}

/**
 * Bounded insertion-order memo remembering settled leg shapes during a Trail Maker session.
 */
class TrailLegMemo {
    private val shapes = LinkedHashMap<TrailLegVisit, TrailLeg>()

    val size: Int
        get() = shapes.size

    fun isEmpty(): Boolean = shapes.isEmpty()

    fun remember(leg: TrailLeg, chosen: Boolean = false) {
        if (!isWorthRemembering(leg.snap)) return
        shapes[if (chosen) leg.visit else TrailLegVisit(leg.ends, null)] = leg
        evictOldest()
    }

    fun leg(ends: TrailLegEnds, arrivingAtId: String): TrailLeg? =
        shapes[TrailLegVisit(ends, arrivingAtId)] ?: shapes[TrailLegVisit(ends, null)]?.copy(id = arrivingAtId)

    fun forget(predicate: (TrailLeg) -> Boolean) {
        shapes.values.removeAll(predicate)
    }

    fun clear() {
        shapes.clear()
    }

    private fun evictOldest() {
        val iterator = shapes.entries.iterator()
        while (shapes.size > CAPACITY && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        const val CAPACITY = 256

        private fun isWorthRemembering(snap: TrailLegSnap): Boolean =
            snap is TrailLegSnap.Snapped || snap is TrailLegSnap.Unmapped
    }
}

/**
 * Bounded oldest-first cache of settled [TrailLegRoute] answers owned by a router across sessions.
 */
class TrailLegAnswerCache {
    private val answers = LinkedHashMap<TrailLegEnds, TrailLegRoute>()

    val size: Int
        get() = answers.size

    operator fun get(ends: TrailLegEnds): TrailLegRoute? = answers[ends]

    fun store(ends: TrailLegEnds, route: TrailLegRoute) {
        if (route.snap.isRetryable) return
        answers[ends] = route
        val iterator = answers.entries.iterator()
        while (answers.size > TrailLegMemo.CAPACITY && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    fun clear() {
        answers.clear()
    }
}

/**
 * Seam for routing a single drawn leg between two stops.
 */
interface TrailLegRouter {
    /** Whether [route] can answer in [mode] now: a mode this router carries, over data it can read. */
    fun supportsMode(mode: TrailTravelMode): Boolean

    /**
     * The way between [ends] in [mode], or `null` when this router has no answer: a mode it does
     * not carry, or no data to route over. A leg with no answer keeps the straight line it was
     * drawn as.
     */
    suspend fun route(ends: TrailLegEnds, mode: TrailTravelMode): TrailLegRoute?
}

/**
 * Pin dropped on the map via long-press, carrying the leg it landed on (if any).
 */
data class TrailDraftDroppedPin(val coordinate: GeoCoordinate, val legEnds: TrailLegEnds? = null, val name: String = "")

/**
 * What the Trail Maker place card sheet is currently presenting.
 */
sealed interface TrailDraftSelection {
    data object DroppedPin : TrailDraftSelection

    data class Stop(val waypointId: String) : TrailDraftSelection

    /** A place *Search This Area* found near the drawing; see [TrailDraftEngine.places]. */
    data class Place(val placeId: String) : TrailDraftSelection

    /**
     * A Wikimedia Commons photo *Search This Area* found near the drawing, by its id
     * ([CommonsTrailPhoto.id]). Held beside the drawing rather than in it; see [TrailDraftFoundPhotos].
     */
    data class Photo(val photoId: String) : TrailDraftSelection
}

/**
 * Where a newly added stop joins the draft route.
 */
sealed interface TrailStopPlacement {
    /** Appended as the new end of the route, or before the return leg on a loop. */
    data object End : TrailStopPlacement

    /** Placed into an open Start or Destination slot. */
    data class Field(val role: TrailStopRole) : TrailStopPlacement

    /** Inserted into the leg at [index], splitting its two endpoints. */
    data class Leg(val index: Int) : TrailStopPlacement
}

/**
 * Human-facing placement summary displayed in the place card before committing a stop.
 */
sealed interface TrailStopPlacementHint {
    data class End(val beforeReturnLeg: Boolean) : TrailStopPlacementHint

    data class Between(val fromRole: TrailStopRole, val toRole: TrailStopRole) : TrailStopPlacementHint
}

/**
 * Single placement resolution driving the place card, temporary map preview, and final edit.
 */
data class TrailDraftStopPromise(
    val placement: TrailStopPlacement?,
    val hint: TrailStopPlacementHint?,
    val offersClosingLoop: Boolean,
    val previewCoordinates: List<GeoCoordinate>
)

/**
 * Nearest leg projection result on the draft route.
 */
data class NearestTrailLeg(val index: Int, val offRouteMeters: Double)

/**
 * Live coordinate of a stop pin currently dragged on the map.
 */
data class TrailWaypointDrag(val index: Int, val coordinate: GeoCoordinate)

/**
 * Place recently picked in Trail Maker stop search.
 */
@Serializable
data class TrailStopRecent(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val subtitle: String = "",
    val latitude: Double,
    val longitude: Double
) {
    val coordinate: GeoCoordinate
        get() = GeoCoordinate(latitude = latitude, longitude = longitude)

    fun isSamePlaceAs(other: TrailStopRecent): Boolean =
        name == other.name && RouteGeometry.distanceMeters(coordinate, other.coordinate) <= SAME_PLACE_METERS

    companion object {
        const val LIMIT = 10
        private const val SAME_PLACE_METERS = 50.0
    }
}

/**
 * Search candidate presented in the Trail Maker stop search sheet.
 */
data class TrailStopSearchResult(val id: String, val name: String, val subtitle: String, val coordinate: GeoCoordinate)

/**
 * Outcome of a Trail Maker stop search: the places that go by the typed name, or why there are none,
 * which tells a name nobody knows ([MapSearchFailureReason.NO_RESULTS]) from a search nobody answered.
 */
sealed interface TrailStopSearchAnswer {
    data class Found(val results: List<TrailStopSearchResult>) : TrailStopSearchAnswer

    data class Failed(val reason: MapSearchFailureReason) : TrailStopSearchAnswer
}

/**
 * Persisted device-local snapshot of an in-progress drawn trail.
 *
 * [travelMode] is stored as it was drawn, so a drawing kept in Cycling or Driving before Trail
 * Maker stopped offering them still reads; [TrailDraftEngine.replace] opens it in the mode's
 * [TrailTravelMode.offeredMode].
 *
 * [savedAs] is the hike this drawing was last to be saved as, so that one whose drawing could not be
 * cleared is found again after the app was closed. Only a hint: it is stored before the hike is
 * written, which may then never have happened, and the hike may be gone and the drawing changed
 * since. A drawing that was never saved has none, nor has one stored before there was this field.
 */
@Serializable
data class StoredTrailDraft(
    val waypoints: List<TrailWaypoint> = emptyList(),
    val snapsToPaths: Boolean = true,
    val travelMode: TrailTravelMode = TrailTravelMode.HIKING,
    val startIsOpen: Boolean = false,
    val chosenLegs: List<TrailLegChoice> = emptyList(),
    val returnsToStart: Boolean = false,
    val places: List<TrailDraftPlace> = emptyList(),
    val savedAs: HikeId? = null
) {
    /**
     * Nothing worth keeping: no stops and no found places. Places found before the first stop are
     * kept, since marking the hut before drawing the walk to it is a useful order to work in.
     */
    val isEmpty: Boolean
        get() = isEmpty(waypoints, places)

    companion object {
        val Empty = StoredTrailDraft()

        internal fun isEmpty(waypoints: List<TrailWaypoint>, places: List<*>): Boolean =
            waypoints.isEmpty() && places.isEmpty()
    }
}

/**
 * Refusal reason when a drawn trail cannot be saved as a hike.
 */
enum class TrailDraftRefusal {
    TOO_SHORT,
    NOT_SAVED
}

/**
 * A place *Search This Area* found near a drawing, stored with the draft so the pins come back
 * after the process is killed. Only what the maker shows and a save keeps is stored.
 */
@Serializable
data class TrailDraftPlace(
    val id: String,
    val latitude: Double,
    val longitude: Double,
    val name: String = "",
    val symbol: String? = null,
    val elevationMeters: Double? = null,
    val osm: TrailPlaceOsm? = null
) {
    fun toTrailPoint(): TrailPoint = TrailPoint(
        id = id,
        hikeId = UNASSIGNED_HIKE_ID,
        coordinate = GeoCoordinate(latitude = latitude, longitude = longitude),
        elevationMeters = elevationMeters,
        name = name,
        symbol = symbol,
        osm = osm
    )

    companion object {
        /** The hike id a found place carries until a save gives it one. */
        val UNASSIGNED_HIKE_ID = HikeId("unassigned")

        fun of(place: TrailPoint): TrailDraftPlace = TrailDraftPlace(
            id = place.id,
            latitude = place.coordinate.latitude,
            longitude = place.coordinate.longitude,
            name = place.name,
            symbol = place.symbol,
            elevationMeters = place.elevationMeters,
            osm = place.osm
        )
    }
}
