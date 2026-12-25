package app.openhikes.core.datastore

import androidx.datastore.core.DataStore
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.DeviceMoment
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.MapStyleChoice
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/**
 * Typed Proto DataStore backing for OpenHikes user settings.
 */
@Suppress("TooManyFunctions")
class OpenHikesPreferencesDataSource @Inject constructor(
    private val userPreferences: DataStore<UserPreferences>,
    private val clock: OpenHikesClock
) {
    /** The actual switch, including read failures. A default must never erase the trail being watched. */
    val trackingSettings: Flow<UserSettings> = userPreferences.data.map { it.toUserSettings() }

    val userSettings: Flow<UserSettings> = trackingSettings
        .catch { exception ->
            if (exception is IOException) {
                // Defaults stand in for what could not be read, except a consent that sends the
                // hiker's line away: an unreadable store never grants what it cannot confirm.
                emit(UserPreferencesSerializer.unreadableRecoveryValue(clock).toUserSettings())
            } else {
                throw exception
            }
        }

    suspend fun setShowsHikingRoutes(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { showsHikingRoutes = enabled }
        }
    }

    suspend fun setAutoPauseEnabled(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { autoPauseEnabled = enabled }
        }
    }

    suspend fun setHikeRemindersEnabled(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { hikeRemindersEnabled = enabled }
        }
    }

    suspend fun setLiveUpdatesEnabled(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { liveUpdatesEnabled = enabled }
        }
    }

    suspend fun setKeepScreenAwake(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { keepScreenAwake = enabled }
        }
    }

    suspend fun setAutoSaveTilesEnabled(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { autoSaveTilesEnabled = enabled }
        }
    }

    suspend fun setSavePhotosToLibrary(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { savePhotosToLibrary = enabled }
        }
    }

    suspend fun setSavesHikesToHealthConnect(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { savesHikesToHealthConnect = enabled }
        }
    }

    /** Turned off, it keeps when, in the same write, so neither is ever stored without the other. */
    suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy {
                if (enabled) {
                    clearBackgroundTrailTrackingOffElapsedMillis()
                    clearBackgroundTrailTrackingOffBootCount()
                } else if (backgroundTrailTrackingEnabled) {
                    backgroundTrailTrackingOffElapsedMillis = clock.monotonicMillis()
                    backgroundTrailTrackingOffBootCount = clock.bootCount()
                }
                backgroundTrailTrackingEnabled = enabled
            }
        }
    }

    suspend fun setCommonsPhotosEnabled(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { commonsPhotosEnabled = enabled }
        }
    }

    suspend fun setTrailPhotosShown(shown: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { trailPhotosHidden = !shown }
        }
    }

    suspend fun setMotionAccessAsked(asked: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { motionAccessAsked = asked }
        }
    }

    suspend fun setMotionDisclosureAccepted(version: Int) {
        userPreferences.updateData { prefs ->
            prefs.copy { motionDisclosureAcceptedVersion = version }
        }
    }

    suspend fun setNotificationsDeclined(declined: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { notificationsDeclined = declined }
        }
    }

    suspend fun setMapStyleChoice(choice: MapStyleChoice) {
        userPreferences.updateData { prefs ->
            prefs.copy {
                mapStyleId = choice.styleId
                val pickedInDarkMode = choice.pickedInDarkMode
                if (pickedInDarkMode == null) {
                    clearMapStylePickedInDarkMode()
                } else {
                    mapStylePickedInDarkMode = pickedInDarkMode
                }
            }
        }
    }

    suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { offlineCountriesExtraDetail = enabled }
        }
    }

    suspend fun setOfflineCountriesElevationData(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { offlineCountriesElevationData = enabled }
        }
    }

    suspend fun setJunctionWarningsEnabled(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { junctionWarningsEnabled = enabled }
        }
    }

    suspend fun setShowsPlacePins(enabled: Boolean) {
        userPreferences.updateData { prefs ->
            prefs.copy { showsPlacePins = enabled }
        }
    }

    suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) {
        userPreferences.updateData { prefs ->
            val current = prefs.hiddenPlaceSymbolsList
                .mapNotNull(TrailPlaceSymbol::fromStoredId)
                .toMutableSet()
            if (visible) {
                current.remove(symbol)
            } else {
                current.add(symbol)
            }
            val sorted = current.map { it.rawValue }.sorted()
            prefs.copy {
                hiddenPlaceSymbols.clear()
                hiddenPlaceSymbols.addAll(sorted)
            }
        }
    }

    suspend fun setHikeListSort(sort: HikeListSort) {
        userPreferences.updateData { prefs ->
            prefs.copy { hikeListSort = sort.rawValue }
        }
    }

    suspend fun setRouteColoring(coloring: RouteColoring) {
        userPreferences.updateData { prefs ->
            prefs.copy { routeColoring = coloring.rawValue }
        }
    }

    suspend fun setWalkShareLayout(layout: WalkShareLayout) {
        userPreferences.updateData { prefs ->
            prefs.copy { walkShareLayoutJson = layout.sanitized().encodeJson() }
        }
    }
}

private fun UserPreferences.trackingOffAt(): DeviceMoment? = if (hasBackgroundTrailTrackingOffElapsedMillis()) {
    DeviceMoment(backgroundTrailTrackingOffElapsedMillis, backgroundTrailTrackingOffBootCount)
} else {
    null
}

private fun UserPreferences.toUserSettings(): UserSettings = UserSettings(
    showsHikingRoutes = if (hasShowsHikingRoutes()) {
        showsHikingRoutes
    } else {
        UserSettings.DEFAULT_SHOWS_HIKING_ROUTES
    },
    autoPauseEnabled = if (hasAutoPauseEnabled()) {
        autoPauseEnabled
    } else {
        UserSettings.DEFAULT_AUTO_PAUSE_ENABLED
    },
    hikeRemindersEnabled = if (hasHikeRemindersEnabled()) {
        hikeRemindersEnabled
    } else {
        UserSettings.DEFAULT_HIKE_REMINDERS_ENABLED
    },
    liveUpdatesEnabled = if (hasLiveUpdatesEnabled()) {
        liveUpdatesEnabled
    } else {
        UserSettings.DEFAULT_LIVE_UPDATES_ENABLED
    },
    keepScreenAwake = keepScreenAwake,
    autoSaveTilesEnabled = autoSaveTilesEnabled,
    savePhotosToLibrary = savePhotosToLibrary,
    savesHikesToHealthConnect = savesHikesToHealthConnect,
    backgroundTrailTrackingEnabled = backgroundTrailTrackingEnabled,
    backgroundTrailTrackingOffAt = trackingOffAt(),
    mapStyleChoice = mapStyleId.takeIf { it.isNotBlank() }?.let { styleId ->
        MapStyleChoice(
            styleId = styleId,
            pickedInDarkMode = mapStylePickedInDarkMode.takeIf { hasMapStylePickedInDarkMode() }
        )
    },
    offlineCountriesExtraDetail = if (hasOfflineCountriesExtraDetail()) {
        offlineCountriesExtraDetail
    } else {
        UserSettings.DEFAULT_OFFLINE_COUNTRIES_EXTRA_DETAIL
    },
    offlineCountriesElevationData = if (hasOfflineCountriesElevationData()) {
        offlineCountriesElevationData
    } else {
        UserSettings.DEFAULT_OFFLINE_COUNTRIES_ELEVATION_DATA
    },
    junctionWarningsEnabled = junctionWarningsEnabled,
    showsPlacePins = if (hasShowsPlacePins()) {
        showsPlacePins
    } else {
        UserSettings.DEFAULT_SHOWS_PLACE_PINS
    },
    hiddenPlaceSymbols = hiddenPlaceSymbolsList.mapNotNull(TrailPlaceSymbol::fromStoredId).toSet(),
    hikeListSort = HikeListSort.fromStoredId(hikeListSort),
    routeColoring = RouteColoring.fromStoredId(routeColoring),
    walkShareLayout = WalkShareLayout.decodeJsonOrStandard(walkShareLayoutJson),
    commonsPhotosEnabled = commonsPhotosEnabled.takeIf { hasCommonsPhotosEnabled() }
        ?: UserSettings.DEFAULT_COMMONS_PHOTOS_ENABLED,
    trailPhotosShown = !trailPhotosHidden,
    motionAccessAsked = motionAccessAsked,
    motionDisclosureAcceptedVersion = motionDisclosureAcceptedVersion,
    notificationsDeclined = notificationsDeclined
)
