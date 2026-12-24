package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.datastore.OpenHikesPreferencesDataSource
import app.openhikes.core.model.DeviceMoment
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareLayout
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/**
 * Proto DataStore-backed [UserSettingsRepository] switching all disk writes onto [ioDispatcher].
 */
@Suppress("TooManyFunctions")
internal class OfflineFirstUserSettingsRepository @Inject constructor(
    private val preferencesDataSource: OpenHikesPreferencesDataSource,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    regionalUnits: RegionalUnitsSource,
    private val darkModeAtLaunch: DarkModeAtLaunch,
    private val clock: OpenHikesClock
) : UserSettingsRepository {
    override val userSettings: Flow<UserSettings> = combine(
        preferencesDataSource.userSettings,
        regionalUnits.changes,
        darkModeAtLaunch.launch
    ) { settings, units, launch ->
        settings.copy(units = units, mapStyleId = launch.styleId(settings.mapStyleChoice))
    }

    override suspend fun setShowsHikingRoutes(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setShowsHikingRoutes(enabled)
    }

    override suspend fun setAutoPauseEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setAutoPauseEnabled(enabled)
    }

    override suspend fun setHikeRemindersEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setHikeRemindersEnabled(enabled)
    }

    override suspend fun setLiveUpdatesEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setLiveUpdatesEnabled(enabled)
    }

    override suspend fun setKeepScreenAwake(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setKeepScreenAwake(enabled)
    }

    override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setAutoSaveTilesEnabled(enabled)
    }

    override suspend fun setSavePhotosToLibrary(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setSavePhotosToLibrary(enabled)
    }

    override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setSavesHikesToHealthConnect(enabled)
    }

    override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        val now = DeviceMoment(elapsedRealtimeMillis = clock.monotonicMillis(), bootCount = clock.bootCount())
        preferencesDataSource.setBackgroundTrailTrackingEnabled(enabled, at = now)
    }

    override suspend fun setCommonsPhotosEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setCommonsPhotosEnabled(enabled)
    }

    override suspend fun setMapStyleId(styleId: String) = saveMapStyle { styleId }

    override suspend fun useOpenHikesMap() = saveMapStyle { darkMode -> MapStyleCatalog.defaultFor(darkMode).id }

    private suspend fun saveMapStyle(styleId: (darkMode: Boolean) -> String) = withContext(ioDispatcher) {
        preferencesDataSource.setMapStyleChoice(darkModeAtLaunch.pick(styleId))
    }

    override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setOfflineCountriesExtraDetail(enabled)
    }

    override suspend fun setOfflineCountriesElevationData(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setOfflineCountriesElevationData(enabled)
    }

    override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setJunctionWarningsEnabled(enabled)
    }

    override suspend fun setShowsPlacePins(enabled: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setShowsPlacePins(enabled)
    }

    override suspend fun setPlaceSymbolVisible(symbol: TrailPlaceSymbol, visible: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setPlaceSymbolVisible(symbol, visible)
    }

    override suspend fun setTrailPhotosShown(shown: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setTrailPhotosShown(shown)
    }

    override suspend fun setMotionAccessAsked(asked: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setMotionAccessAsked(asked)
    }

    override suspend fun setMotionDisclosureAccepted(version: Int) = withContext(ioDispatcher) {
        preferencesDataSource.setMotionDisclosureAccepted(version)
    }

    override suspend fun setNotificationsDeclined(declined: Boolean) = withContext(ioDispatcher) {
        preferencesDataSource.setNotificationsDeclined(declined)
    }

    override suspend fun setHikeListSort(sort: HikeListSort) = withContext(ioDispatcher) {
        preferencesDataSource.setHikeListSort(sort)
    }

    override suspend fun setRouteColoring(coloring: RouteColoring) = withContext(ioDispatcher) {
        preferencesDataSource.setRouteColoring(coloring)
    }

    override suspend fun setWalkShareLayout(layout: WalkShareLayout) = withContext(ioDispatcher) {
        preferencesDataSource.setWalkShareLayout(layout)
    }
}
