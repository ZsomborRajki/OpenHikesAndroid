package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * Preferences persisted locally via Proto DataStore, plus the system's regional display units.
 *
 * @property units Derived from the device’s region and measurement preferences, never stored.
 *
 * @property mapStyleId The map style in use, worked out from [mapStyleChoice] and the phone’s dark
 *   mode at launch, never stored.
 *
 * @property mapStyleChoice What the hiker picked in Map Modes, `null` while they never did.
 *
 * @property autoSaveTilesEnabled *Auto-Save Tiles*: keep the map tiles fetched within reach of the
 *   selected hike, so its map draws with no signal (`BrowsedTileKeeper` in `:core:map`). Off by
 *   default, as on iPhone; turning it off keeps what is already kept.
 */
@Serializable
data class UserSettings(
    val units: RegionalUnits = RegionalUnits(),
    val showsHikingRoutes: Boolean = DEFAULT_SHOWS_HIKING_ROUTES,
    val autoPauseEnabled: Boolean = DEFAULT_AUTO_PAUSE_ENABLED,
    val hikeRemindersEnabled: Boolean = DEFAULT_HIKE_REMINDERS_ENABLED,
    val liveUpdatesEnabled: Boolean = DEFAULT_LIVE_UPDATES_ENABLED,
    val keepScreenAwake: Boolean = DEFAULT_KEEP_SCREEN_AWAKE,
    val autoSaveTilesEnabled: Boolean = DEFAULT_AUTO_SAVE_TILES_ENABLED,
    val savePhotosToLibrary: Boolean = DEFAULT_SAVE_PHOTOS_TO_LIBRARY,
    val savesHikesToHealthConnect: Boolean = DEFAULT_SAVES_HIKES_TO_HEALTH_CONNECT,
    /** *Background Trail Tracking*: see [TrailArming]. */
    val backgroundTrailTrackingEnabled: Boolean = DEFAULT_BACKGROUND_TRAIL_TRACKING_ENABLED,
    /**
     * When the hiker last turned *Background Trail Tracking* off; `null` while it is on or never
     * was. Locations measured before it may be ones the feature checked, which stay on the phone.
     */
    val backgroundTrailTrackingOffAt: DeviceMoment? = null,
    val mapStyleId: String = MapStyleId.OPENHIKES,
    val mapStyleChoice: MapStyleChoice? = null,
    val offlineCountriesExtraDetail: Boolean = DEFAULT_OFFLINE_COUNTRIES_EXTRA_DETAIL,
    val offlineCountriesElevationData: Boolean = DEFAULT_OFFLINE_COUNTRIES_ELEVATION_DATA,
    val junctionWarningsEnabled: Boolean = DEFAULT_JUNCTION_WARNINGS_ENABLED,
    val showsPlacePins: Boolean = DEFAULT_SHOWS_PLACE_PINS,
    val hiddenPlaceSymbols: Set<TrailPlaceSymbol> = emptySet(),
    val hikeListSort: HikeListSort = HikeListSort.Default,
    val routeColoring: RouteColoring = RouteColoring.Default,
    val walkShareLayout: WalkShareLayout = WalkShareLayout.Standard,
    val commonsPhotosEnabled: Boolean = DEFAULT_COMMONS_PHOTOS_ENABLED,
    /**
     * Trail Maker's *Photos* chip: whether *Search This Area* asks Wikimedia Commons for photos
     * too. On until the hiker turns it off, as on iOS, and kept app-wide like the place kinds.
     */
    val trailPhotosShown: Boolean = DEFAULT_TRAIL_PHOTOS_SHOWN,
    /**
     * Whether OpenHikes has asked for the physical activity permission Auto-Pause's motion
     * sensors need. The recording screen offers it once, when a recording runs with Auto-Pause
     * on, and either answer (Not Now too, which never puts Android's prompt up) sets this; after
     * that only the Motion Sensors row in Settings asks again. It says the hiker was asked, not
     * that Android's prompt went up.
     */
    val motionAccessAsked: Boolean = false,
    /**
     * The version of the Motion Sensors explanation the hiker last chose Continue on, `0` for
     * none: what they agreed OpenHikes may use the step counter for ([MotionSensorsDisclosure]).
     */
    val motionDisclosureAcceptedVersion: Int = 0,
    /**
     * Whether the hiker turned down, or closed, Android's notification question when a hike started
     * without them: OpenHikes asks no more, and Settings says why no notification shows. Forgotten
     * once notifications are allowed, so a hiker whose grant Android itself takes back from an app
     * unused all winter is asked again.
     */
    val notificationsDeclined: Boolean = false,
    /** Used by the empty library and deletion confirmation. Account details stay in Backup. */
    val driveSyncEnabled: Boolean = false
) {
    val distanceUnit: DistanceUnit
        get() = units.distance

    val shownSearchPlaceSymbols: Set<TrailPlaceSymbol>
        get() = TrailPointQuery.searchableSymbols.toSet() - hiddenPlaceSymbols

    companion object {
        const val DEFAULT_SHOWS_HIKING_ROUTES = true
        const val DEFAULT_AUTO_PAUSE_ENABLED = true
        const val DEFAULT_HIKE_REMINDERS_ENABLED = true
        const val DEFAULT_LIVE_UPDATES_ENABLED = true
        const val DEFAULT_KEEP_SCREEN_AWAKE = false
        const val DEFAULT_AUTO_SAVE_TILES_ENABLED = false
        const val DEFAULT_SAVE_PHOTOS_TO_LIBRARY = false

        /**
         * Off until the hiker turns it on: Health Connect is their most sensitive store, and
         * recording a walk is no reason for OpenHikes to write into it.
         */
        const val DEFAULT_SAVES_HIKES_TO_HEALTH_CONNECT = false

        /**
         * Off until the hiker turns it on: it is the one feature that asks for location all the
         * time, and Android asks the hiker for that only when they choose it.
         */
        const val DEFAULT_BACKGROUND_TRAIL_TRACKING_ENABLED = false
        const val DEFAULT_OFFLINE_COUNTRIES_EXTRA_DETAIL = true
        const val DEFAULT_OFFLINE_COUNTRIES_ELEVATION_DATA = true
        const val DEFAULT_JUNCTION_WARNINGS_ENABLED = false
        const val DEFAULT_SHOWS_PLACE_PINS = true

        /**
         * *Add Photos from Wikimedia Commons* is on until the hiker turns it off, as on iOS: see
         * `HikeCommonsPhotos`.
         */
        const val DEFAULT_COMMONS_PHOTOS_ENABLED = true
        const val DEFAULT_TRAIL_PHOTOS_SHOWN = true
    }
}
