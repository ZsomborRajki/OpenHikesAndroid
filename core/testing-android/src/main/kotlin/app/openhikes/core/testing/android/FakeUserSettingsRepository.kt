package app.openhikes.core.testing.android

import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory [UserSettingsRepository] fake for deterministic JVM and Compose tests.
 */
@Suppress("TooManyFunctions")
class FakeUserSettingsRepository(
    initialSettings: UserSettings = UserSettings(),
    settingsFlowOverride: Flow<UserSettings>? = null
) : UserSettingsRepository {
    private val settingsState = MutableStateFlow(initialSettings)

    override val userSettings: Flow<UserSettings> = settingsFlowOverride ?: settingsState.asStateFlow()

    val currentSettings: UserSettings
        get() = settingsState.value

    /**
     * When non-null, consumed once on the next preference mutation and thrown before updating state.
     */
    var nextWriteFailure: IOException? = null

    private fun consumeWriteFailureIfPresent() {
        val failure = nextWriteFailure ?: return
        nextWriteFailure = null
        throw failure
    }

    fun changeRegionalUnits(units: RegionalUnits) {
        settingsState.update { it.copy(units = units) }
    }

    override suspend fun setShowsHikingRoutes(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(showsHikingRoutes = enabled) }
    }

    override suspend fun setAutoPauseEnabled(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(autoPauseEnabled = enabled) }
    }

    override suspend fun setHikeRemindersEnabled(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(hikeRemindersEnabled = enabled) }
    }

    override suspend fun setLiveUpdatesEnabled(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(liveUpdatesEnabled = enabled) }
    }

    override suspend fun setKeepScreenAwake(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(keepScreenAwake = enabled) }
    }

    override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(autoSaveTilesEnabled = enabled) }
    }

    override suspend fun setSavePhotosToLibrary(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(savePhotosToLibrary = enabled) }
    }

    override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(savesHikesToHealthConnect = enabled) }
    }

    override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(backgroundTrailTrackingEnabled = enabled) }
    }

    override suspend fun setCommonsPhotosEnabled(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(commonsPhotosEnabled = enabled) }
    }

    override suspend fun setMapStyleId(styleId: String) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(mapStyleId = styleId) }
    }

    override suspend fun useOpenHikesMap() = setMapStyleId(MapStyleId.OPENHIKES)

    override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(offlineCountriesExtraDetail = enabled) }
    }

    override suspend fun setOfflineCountriesElevationData(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(offlineCountriesElevationData = enabled) }
    }

    override suspend fun setJunctionWarningsEnabled(enabled: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(junctionWarningsEnabled = enabled) }
    }

    /** Holds place pin writes until completed, like a slow disk. */
    var placePinsGate: CompletableDeferred<Unit>? = null

    override suspend fun setShowsPlacePins(enabled: Boolean) {
        placePinsGate?.await()
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(showsPlacePins = enabled) }
    }

    override suspend fun setTrailPhotosShown(shown: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(trailPhotosShown = shown) }
    }

    override suspend fun setMotionAccessAsked(asked: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(motionAccessAsked = asked) }
    }

    override suspend fun setMotionDisclosureAccepted(version: Int) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(motionDisclosureAcceptedVersion = version) }
    }

    override suspend fun setNotificationsDeclined(declined: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(notificationsDeclined = declined) }
    }

    override suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) {
        consumeWriteFailureIfPresent()
        settingsState.update { current ->
            val nextHidden = if (visible) {
                current.hiddenPlaceSymbols - symbol
            } else {
                current.hiddenPlaceSymbols + symbol
            }
            current.copy(hiddenPlaceSymbols = nextHidden)
        }
    }

    override suspend fun setHikeListSort(sort: HikeListSort) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(hikeListSort = sort) }
    }

    override suspend fun setRouteColoring(coloring: RouteColoring) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(routeColoring = coloring) }
    }

    override suspend fun setWalkShareLayout(layout: WalkShareLayout) {
        consumeWriteFailureIfPresent()
        settingsState.update { it.copy(walkShareLayout = layout.sanitized()) }
    }
}
