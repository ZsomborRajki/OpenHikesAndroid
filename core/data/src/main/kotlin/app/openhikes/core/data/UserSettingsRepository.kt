package app.openhikes.core.data

import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import kotlinx.coroutines.flow.Flow

/**
 * Main-safe repository contract for reading and updating OpenHikes user settings.
 */
@Suppress("TooManyFunctions")
interface UserSettingsRepository {
    /**
     * Stored preferences with display units resolved from Android’s current region, and the map
     * style from the hiker’s pick and the phone’s dark mode at launch.
     */
    val userSettings: Flow<UserSettings>

    /** Tracking needs the stored switch and its last off time, with read failures left visible. */
    val trackingSettings: Flow<UserSettings>
        get() = userSettings

    suspend fun setShowsHikingRoutes(enabled: Boolean)

    suspend fun setAutoPauseEnabled(enabled: Boolean)

    suspend fun setHikeRemindersEnabled(enabled: Boolean)

    suspend fun setLiveUpdatesEnabled(enabled: Boolean)

    suspend fun setKeepScreenAwake(enabled: Boolean)

    suspend fun setAutoSaveTilesEnabled(enabled: Boolean)

    suspend fun setSavePhotosToLibrary(enabled: Boolean)

    suspend fun setSavesHikesToHealthConnect(enabled: Boolean)

    suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean)

    suspend fun setCommonsPhotosEnabled(enabled: Boolean)

    /** Saves the hiker’s pick of a map, which [DarkModeAtLaunch] holds against the phone’s theme. */
    suspend fun setMapStyleId(styleId: String)

    /** Picks the OpenHikes map for the phone’s theme now: OpenHikes Dark in dark mode. */
    suspend fun useOpenHikesMap()

    suspend fun setOfflineCountriesExtraDetail(enabled: Boolean)

    suspend fun setOfflineCountriesElevationData(enabled: Boolean)

    suspend fun setJunctionWarningsEnabled(enabled: Boolean)

    suspend fun setShowsPlacePins(enabled: Boolean)

    suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean)

    /** Trail Maker's *Photos* chip; see [app.openhikes.core.model.UserSettings.trailPhotosShown]. */
    suspend fun setTrailPhotosShown(shown: Boolean)

    /** See [app.openhikes.core.model.UserSettings.motionAccessAsked]. */
    suspend fun setMotionAccessAsked(asked: Boolean)

    /** See [app.openhikes.core.model.UserSettings.motionDisclosureAcceptedVersion]. */
    suspend fun setMotionDisclosureAccepted(version: Int)

    /** See [app.openhikes.core.model.UserSettings.notificationsDeclined]. */
    suspend fun setNotificationsDeclined(declined: Boolean)

    suspend fun setHikeListSort(sort: HikeListSort)

    suspend fun setRouteColoring(coloring: RouteColoring)

    suspend fun setWalkShareLayout(layout: WalkShareLayout)
}
