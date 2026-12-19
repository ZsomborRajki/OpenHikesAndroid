package app.openhikes.core.map

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.DownloadedBasemapCoverage
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapBasemapDecision
import app.openhikes.core.model.MapBasemapNotice
import app.openhikes.core.model.MapBasemapSession
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.OfflineBasemapPolicy
import app.openhikes.core.model.RefusedMapPolicy
import app.openhikes.core.model.UserSettings
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.withIndex

/**
 * Decides, for the whole app, which style the map draws when the hiker's chosen style needs a
 * connection it does not have, and which basemap notice the map shows (see [OfflineBasemapPolicy]).
 *
 * What the hiker says here (show the downloaded map, dismiss a notice) and which online styles were
 * drawn this session live only in memory: a new launch starts over and the chosen style stays as
 * saved. Coverage is worked out only while the map could need the downloads (offline, with a style
 * that cannot draw or OpenHikes's own), off the main thread, once the camera has come to rest for
 * [COVERAGE_SETTLE_MILLIS], and passed on only when it changes: a pan or a fling costs nothing here.
 *
 * A connection that is lost counts at once, but one that comes back counts only once it has held for
 * [RETURN_HOLD_MILLIS]. At the edge of coverage a signal comes and goes every few seconds, and each
 * swap between the downloaded map and the chosen style reloads the whole basemap; holding the return
 * keeps the downloaded map on screen until the chosen style has a real chance to load.
 *
 * A raster style with tiles kept near a hike draws offline where they were kept, and nowhere else.
 * So offline it counts as drawing only while a kept tile of it lies under the camera's center at
 * about the zoom shown; elsewhere it is a cold miss like any style never drawn, and the downloaded
 * map is offered as ever. That is looked up in memory, once the camera has come to rest.
 *
 * Online, the map drawn can still fail to load when its server refuses its tiles ([tileRefusals]
 * says which maps; see [MapTileRefusalWatch]). That gets a notice of its own, offering Map Modes,
 * when no offline notice is showing ([RefusedMapPolicy]); what is drawn does not change. Which map
 * is on screen, and whether it can be asked for, is told to [tileRefusals] from here.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@Suppress("LongParameterList") // Hilt-injected: each is a seam the decision reads.
class MapBasemapCoordinator @Inject constructor(
    userSettingsRepository: UserSettingsRepository,
    offlineCountryRepository: OfflineCountryRepository,
    mapNetworkPolicy: MapNetworkPolicy,
    private val mapCameraTracker: MapCameraTracker,
    private val keptTiles: KeptTileStore,
    private val mapProviderKeys: MapProviderKeys,
    proEntitlementRepository: ProEntitlementRepository,
    private val tileRefusals: MapTileRefusals,
    @ApplicationScope scope: CoroutineScope,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    private val sessionState = MutableStateFlow(MapBasemapSession())

    /** What the hiker said about the basemap this session, and which online styles were drawn. */
    val session: StateFlow<MapBasemapSession> = sessionState.asStateFlow()

    private val coverage: Flow<DownloadedBasemapCoverage> = combine(
        offlineCountryRepository.state,
        mapCameraTracker.cameraState.map { it.center }.distinctUntilChanged().debounce(COVERAGE_SETTLE_MILLIS)
    ) { offlineState, center -> OfflineBasemapPolicy.coverage(offlineState, center) }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)

    val decision: StateFlow<MapBasemapDecision> = combine(
        combine(
            userSettingsRepository.userSettings
                .catch { exception -> if (exception is IOException) emit(UserSettings()) else throw exception },
            proEntitlementRepository.entitlement
        ) { settings, entitlement -> MapStyleCatalog.renderable(settings.mapStyleId, mapProviderKeys, entitlement) }
            .distinctUntilChanged(),
        mapNetworkPolicy.allowsInteractiveMapRequests.holdingReturn(RETURN_HOLD_MILLIS),
        sessionState
    ) { chosenStyle, allowsRemoteRequests, session -> Triple(chosenStyle, allowsRemoteRequests, session) }
        // The hiker's choice, as drawn, is what puts a map on screen for the refusal notice: not the
        // downloaded map standing in for it, nor the renderer drawing it again.
        .onEach { (chosenStyle, allowsRemoteRequests, _) ->
            tileRefusals.onMapShown(chosenStyle.id, allowsRemoteRequests)
        }
        .flatMapLatest { (chosenStyle, allowsRemoteRequests, session) ->
            val keptInViewNow = if (!allowsRemoteRequests && chosenStyle.id in session.keptStyleIds) {
                keptTilesInView(chosenStyle)
            } else {
                flowOf(false)
            }
            keptInViewNow.flatMapLatest { keptInView ->
                val mayNeedDownloads = !allowsRemoteRequests &&
                    (
                        !OfflineBasemapPolicy.needsConnection(chosenStyle) ||
                            OfflineBasemapPolicy.isColdMiss(
                                style = chosenStyle,
                                allowsRemoteRequests = false,
                                session = session,
                                keptTilesInView = keptInView
                            )
                        )
                val coverageNow = if (mayNeedDownloads) coverage else flowOf(DownloadedBasemapCoverage.NONE)
                coverageNow.map { covered ->
                    OfflineBasemapPolicy.decide(chosenStyle, allowsRemoteRequests, covered, session, keptInView)
                }
            }
        }
        .distinctUntilChanged()
        .let { offline ->
            combine(offline, tileRefusals.refusedStyleIds, sessionState) { decision, refused, session ->
                RefusedMapPolicy.decide(decision, refused, session)
            }
        }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = MapBasemapDecision(chosenStyleId = MapStyleCatalog.default.id)
        )

    /**
     * Whether a kept tile of [style] lies under the camera's center at about the zoom shown, from
     * [KEPT_ZOOMS_BELOW] zooms out to one in (a raster tile of 256 pixels sits a zoom deeper than
     * the camera's). Further out, a kept tile would be too coarse to stand for the map. The check is
     * a few lookups in memory, so it follows the camera undebounced: only a change of answer passes,
     * and the downloaded-map coverage after it waits for the camera to rest once, not twice.
     */
    private fun keptTilesInView(style: MapStyle): Flow<Boolean> {
        val source = KeptTileSource.forRasterStyle(style) ?: return flowOf(false)
        return combine(mapCameraTracker.cameraState, keptTiles.usage) { camera, _ ->
            keptTileUnder(source, camera.center, camera.zoom)
        }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)
    }

    private fun keptTileUnder(source: KeptTileSource, center: GeoCoordinate, zoom: Double): Boolean {
        val deepest = (zoom.toInt() + 1).coerceAtMost(source.maximumKeptZoom)
        val shallowest = (zoom.toInt() - KEPT_ZOOMS_BELOW).coerceAtLeast(0)
        return (shallowest..deepest).any { z -> keptTiles.isKept(KeptTileKey.containing(source, z, center)) }
    }

    /** Called by the renderer once an online style has drawn while a connection was allowed. */
    fun onRemoteStyleDrawn(styleId: String) {
        if (styleId in sessionState.value.loadedRemoteStyleIds) return
        sessionState.update { it.copy(loadedRemoteStyleIds = it.loadedRemoteStyleIds + styleId) }
    }

    /** Called with the online styles whose tiles are kept on this device, whenever they change. */
    fun onKeptStylesChanged(styleIds: Set<String>) {
        if (styleIds == sessionState.value.keptStyleIds) return
        sessionState.update { it.copy(keptStyleIds = styleIds) }
    }

    /** The hiker asked to see the downloaded map while [chosenStyleId] cannot draw. */
    fun useDownloadedMap(chosenStyleId: String) {
        sessionState.update { it.copy(downloadedMapStyleIds = it.downloadedMapStyleIds + chosenStyleId) }
    }

    /** The hiker closed [notice]: it does not show again this session. */
    fun dismissNotice(notice: MapBasemapNotice) {
        sessionState.update { it.copy(dismissedNotices = it.dismissedNotices + notice) }
    }

    companion object {
        /** How long the camera rests before the downloads under its center are looked up again. */
        const val COVERAGE_SETTLE_MILLIS = 250L

        /** How long a connection that came back must hold before the chosen style is drawn again. */
        const val RETURN_HOLD_MILLIS = 10_000L

        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val KEPT_ZOOMS_BELOW = 3
    }
}

/**
 * Passes `false` on at once, and `true` only after it has held for [holdMillis] (the first value
 * as it is, so a launch with a connection is not delayed).
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Boolean>.holdingReturn(holdMillis: Long): Flow<Boolean> = withIndex()
    .transformLatest { (index, allowed) ->
        if (allowed && index > 0) delay(holdMillis)
        emit(allowed)
    }
    .distinctUntilChanged()
