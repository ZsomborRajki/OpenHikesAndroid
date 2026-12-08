package app.openhikes.core.model

/**
 * How the map camera relates to the hiker's live position.
 */
enum class HikerTrackingMode {
    /** The camera moves freely; the location dot is only drawn. */
    FREE,

    /** The camera stays centered on the hiker with north up. */
    FOLLOW,

    /** The camera stays centered on the hiker and turns to face the way they are heading. */
    FOLLOW_HEADING
}

/**
 * What a tap on the map's My Location button should do.
 */
sealed interface MyLocationTapOutcome {
    /** Location access is missing, so the system permission prompt must be shown first. */
    data object RequestPermission : MyLocationTapOutcome

    /** The camera should track the hiker in [mode]. */
    data class Track(val mode: HikerTrackingMode) : MyLocationTapOutcome
}

/**
 * Where the camera should move to keep tracking the hiker. A `null` [zoom] or [bearing] leaves that
 * part of the camera as the hiker last set it.
 */
data class HikerCameraTarget(val center: GeoCoordinate, val zoom: Double? = null, val bearing: Double? = null)

/**
 * Pure rules for the My Location button, mirroring the three states hikers know from Google Maps:
 * a first tap centers and follows, a second tap turns the map to the hiker's heading, and a third
 * returns to north-up following. Moving the map by hand always releases the camera, and tapping
 * the compass leaves heading-up for north-up following.
 */
object MyLocationPolicy {
    /**
     * Closest zoom the camera settles on when a tap starts following from a zoomed-out map.
     * Roughly a 1 km wide phone viewport: near enough to read the trail the hiker stands on.
     */
    const val FOLLOW_MINIMUM_ZOOM = 15.0

    fun onButtonTap(current: HikerTrackingMode, hasLocationAccess: Boolean, hasHeading: Boolean): MyLocationTapOutcome =
        when {
            !hasLocationAccess -> MyLocationTapOutcome.RequestPermission
            current == HikerTrackingMode.FOLLOW && hasHeading ->
                MyLocationTapOutcome.Track(HikerTrackingMode.FOLLOW_HEADING)
            else -> MyLocationTapOutcome.Track(HikerTrackingMode.FOLLOW)
        }

    /**
     * Mode after the hiker pans, zooms, or rotates the map by hand.
     */
    fun onMapGesture(): HikerTrackingMode = HikerTrackingMode.FREE

    /**
     * Mode after the hiker taps the compass to turn the map north-up. Heading-up would turn the map
     * straight back on the next compass update, so it gives way to north-up following; the camera
     * keeps following the hiker either way.
     */
    fun onResetNorth(current: HikerTrackingMode): HikerTrackingMode =
        if (current == HikerTrackingMode.FOLLOW_HEADING) HikerTrackingMode.FOLLOW else current

    /**
     * Mode once the permission prompt is answered: following starts only when access was granted.
     */
    fun onPermissionResult(granted: Boolean): HikerTrackingMode =
        if (granted) HikerTrackingMode.FOLLOW else HikerTrackingMode.FREE

    /**
     * Heading-up needs a heading; when it disappears the camera falls back to north-up following.
     */
    fun reconcile(current: HikerTrackingMode, hasHeading: Boolean): HikerTrackingMode =
        if (current == HikerTrackingMode.FOLLOW_HEADING && !hasHeading) HikerTrackingMode.FOLLOW else current

    /**
     * Zoom to settle on when following begins: never zooms the hiker out, only in to
     * [FOLLOW_MINIMUM_ZOOM].
     */
    fun zoomForFollow(currentZoom: Double): Double = maxOf(currentZoom, FOLLOW_MINIMUM_ZOOM)

    /**
     * The part of [position] the camera follows in [mode]: where the hiker stands, plus their
     * heading only while heading-up. Camera moves are keyed on it, so compass ticks and accuracy
     * changes that would not move the camera never restart, and so never cut short, a camera
     * animation already under way.
     */
    fun cameraSubject(mode: HikerTrackingMode, position: HikerPosition): HikerPosition = HikerPosition(
        coordinate = position.coordinate,
        headingDegrees = position.headingDegrees.takeIf { mode == HikerTrackingMode.FOLLOW_HEADING }
    )

    /**
     * Camera move that keeps [position] tracked in [mode], or `null` when the camera is free.
     *
     * [lastAppliedMode] is the mode of the previous move this function produced, or
     * [HikerTrackingMode.FREE] when tracking has just begun. It decides the two one-off
     * adjustments: the zoom-in happens only on the first move after the camera was free, so
     * zooming out with the zoom controls while being followed is not undone by the next fix, and
     * the map returns to north-up only when leaving heading-up, so a rotation chosen by hand
     * survives a plain re-center.
     */
    fun cameraTarget(
        mode: HikerTrackingMode,
        lastAppliedMode: HikerTrackingMode,
        position: HikerPosition,
        currentZoom: Double
    ): HikerCameraTarget? {
        if (mode == HikerTrackingMode.FREE) return null
        val zoom = if (lastAppliedMode == HikerTrackingMode.FREE) zoomForFollow(currentZoom) else null
        val bearing = when {
            mode == HikerTrackingMode.FOLLOW_HEADING -> position.headingDegrees
            lastAppliedMode == HikerTrackingMode.FOLLOW_HEADING -> NORTH_UP_BEARING
            else -> null
        }
        return HikerCameraTarget(center = position.coordinate, zoom = zoom, bearing = bearing)
    }

    private const val NORTH_UP_BEARING = 0.0
}
