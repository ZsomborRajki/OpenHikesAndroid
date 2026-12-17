package app.openhikes.core.map

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.DownloadedBasemapCoverage
import app.openhikes.core.model.MapBasemapDecision
import app.openhikes.core.model.MapBasemapNotice
import app.openhikes.core.model.MapBasemapSession
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.OfflineBasemapPolicy
import app.openhikes.core.model.UserSettings
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * Decides, for the whole app, which style the map draws when the hiker's chosen style needs a
 * connection it does not have, and which basemap notice the map shows (see [OfflineBasemapPolicy]).
 *
 * What the hiker says here (show the downloaded map, dismiss a notice) and which online styles were
 * drawn this session live only in memory: a new launch starts over and the chosen style stays as
 * saved. Coverage is worked out only while the map could need the downloads (offline, with a style
 * that cannot draw or OpenHikes's own), off the main thread, and passed on only when it changes, so
 * camera frames reach nothing but this check.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class MapBasemapCoordinator @Inject constructor(
    userSettingsRepository: UserSettingsRepository,
    offlineCountryRepository: OfflineCountryRepository,
    mapNetworkPolicy: MapNetworkPolicy,
    mapCameraTracker: MapCameraTracker,
    private val mapProviderKeys: MapProviderKeys,
    @ApplicationScope scope: CoroutineScope,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
) {
    private val sessionState = MutableStateFlow(MapBasemapSession())

    /** What the hiker said about the basemap this session, and which online styles were drawn. */
    val session: StateFlow<MapBasemapSession> = sessionState.asStateFlow()

    private val coverage: Flow<DownloadedBasemapCoverage> = combine(
        offlineCountryRepository.state,
        mapCameraTracker.cameraState.map { it.center }.distinctUntilChanged()
    ) { offlineState, center -> OfflineBasemapPolicy.coverage(offlineState, center) }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)

    val decision: StateFlow<MapBasemapDecision> = combine(
        userSettingsRepository.userSettings
            .catch { exception -> if (exception is IOException) emit(UserSettings()) else throw exception }
            .map { MapStyleCatalog.renderable(it.mapStyleId, mapProviderKeys) }
            .distinctUntilChanged(),
        mapNetworkPolicy.allowsInteractiveMapRequests,
        sessionState
    ) { chosenStyle, allowsRemoteRequests, session -> Triple(chosenStyle, allowsRemoteRequests, session) }
        .flatMapLatest { (chosenStyle, allowsRemoteRequests, session) ->
            val mayNeedDownloads = !allowsRemoteRequests &&
                (
                    !OfflineBasemapPolicy.needsConnection(chosenStyle) ||
                        OfflineBasemapPolicy.isColdMiss(chosenStyle, allowsRemoteRequests = false, session)
                    )
            val coverageNow = if (mayNeedDownloads) coverage else flowOf(DownloadedBasemapCoverage.NONE)
            coverageNow.map { covered ->
                OfflineBasemapPolicy.decide(chosenStyle, allowsRemoteRequests, covered, session)
            }
        }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = MapBasemapDecision(chosenStyleId = MapStyleCatalog.default.id)
        )

    /** Called by the renderer once an online style has drawn while a connection was allowed. */
    fun onRemoteStyleDrawn(styleId: String) {
        if (styleId in sessionState.value.loadedRemoteStyleIds) return
        sessionState.update { it.copy(loadedRemoteStyleIds = it.loadedRemoteStyleIds + styleId) }
    }

    /** The hiker asked to see the downloaded map while [chosenStyleId] cannot draw. */
    fun useDownloadedMap(chosenStyleId: String) {
        sessionState.update { it.copy(downloadedMapStyleIds = it.downloadedMapStyleIds + chosenStyleId) }
    }

    /** The hiker closed [notice]: it does not show again this session. */
    fun dismissNotice(notice: MapBasemapNotice) {
        sessionState.update { it.copy(dismissedNotices = it.dismissedNotices + notice) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
