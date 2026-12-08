package app.openhikes.core.model

/**
 * A place on the map and how closely it is shown: what the map remembers between launches.
 */
data class MapViewpoint(val center: GeoCoordinate, val zoom: Double)

/**
 * Where the map opens. [viewpoint] is `null` for the app's default spot. [isOnHiker] says the
 * opening already shows the hiker (or a start a test named), which spends the one chance the map
 * has to glide to the hiker's first fix.
 */
data class MapLaunchOpening(val viewpoint: MapViewpoint?, val isOnHiker: Boolean)

/**
 * Pure rules for where the map opens, mirroring iOS: on the hiker when the app may know where they
 * are, else where the hiker last left the map, else the default spot.
 *
 * The hiker's position is used only when location access was already granted; the app never asks
 * for it at launch. When only a fresh fix can tell where they are, the map opens on the saved spot
 * and glides to the hiker once that fix arrives, unless the hiker has meanwhile moved the map, asked
 * to be followed, or opened something that frames the map itself. That chance comes once per launch
 * and is spent rather than saved, so a late fix never pulls a map the hiker has started using.
 */
object MapLaunchCamera {
    /**
     * Zoom the map opens at on the hiker: about 2 km across a phone in the Alps, the region iOS
     * centers on the hiker's first fix.
     */
    const val HIKER_ZOOM = 13.5

    /**
     * Where the map opens, in order of preference: a start the launch named (UI tests), the
     * hiker's last known position, the saved [MapViewpoint], or the default spot.
     */
    fun opening(
        namedStart: GeoCoordinate?,
        namedStartZoom: Double,
        hikerCoordinate: GeoCoordinate?,
        saved: MapViewpoint?
    ): MapLaunchOpening = when {
        namedStart != null -> MapLaunchOpening(MapViewpoint(namedStart, namedStartZoom), isOnHiker = true)
        hikerCoordinate != null -> MapLaunchOpening(MapViewpoint(hikerCoordinate, HIKER_ZOOM), isOnHiker = true)
        else -> MapLaunchOpening(saved, isOnHiker = false)
    }

    /**
     * Whether the hiker's first fix may still move the camera. [hasHikerMovedMap] covers any pan,
     * zoom, or rotation by hand; [hasFramedSomething] any camera move asked for since launch (a hike
     * opened from a widget, a searched place, a recording following the hiker); [isFollowingHiker]
     * the My Location button, which already keeps the hiker in view.
     */
    fun mayGlideToFirstFix(
        opening: MapLaunchOpening,
        hasHikerMovedMap: Boolean,
        hasFramedSomething: Boolean,
        isFollowingHiker: Boolean
    ): Boolean = !opening.isOnHiker && !hasHikerMovedMap && !hasFramedSomething && !isFollowingHiker
}
