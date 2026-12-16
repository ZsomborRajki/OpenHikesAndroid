package app.openhikes.core.model

/**
 * Result of routing a stretch between two spots (optionally through a pulled midpoint).
 *
 * [isMapped] is `true` only when every leg of the way follows mapped trails.
 */
data class RoutedStretchWay(val coordinates: List<GeoCoordinate>, val isMapped: Boolean)

/**
 * Seam for trail-aware stretch routing used by Edit Route (*Follow Trails*, *Close Loop*, and map pulls).
 *
 * Returns `null` if cancelled or unavailable; returns [RoutedStretchWay.isMapped] = `false` when no
 * mapped trail connects the requested endpoints.
 */
interface RouteStretchRouter {
    /**
     * Whether this router can snap stretches onto mapped trails (gates the *Follow Trails* action).
     */
    val supportsMappedRouting: Boolean
        get() = true

    suspend fun routeWay(from: GeoCoordinate, to: GeoCoordinate, through: GeoCoordinate? = null): RoutedStretchWay?

    /**
     * The trail forks [profile]'s walked line passes, which bound a stretch pulled on the map, or
     * `null` where no trail graph can be had for it. Installed data is read first.
     */
    suspend fun forksAlong(profile: RouteProfile): LineForks? = null
}
