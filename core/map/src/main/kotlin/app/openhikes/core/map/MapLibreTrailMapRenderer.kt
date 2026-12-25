package app.openhikes.core.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.MapStyleKind
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.VectorTileSource
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.ui.testing.OpenHikesTestTags
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.RasterLayer
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MapUiOptions
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.resource.ConnectivityMode
import org.maplibre.compose.resource.MapConnectivity
import org.maplibre.compose.sources.VectorTileProvider
import org.maplibre.compose.sources.rememberRasterTileSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.DpPadding
import org.maplibre.compose.util.toDpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position

/**
 * What the map draws for the chosen style: its base, and whether the hiking-routes layer goes over
 * it. The hiking routes are drawn from OpenHikes's own route squares, kept on the phone once seen,
 * so they are drawn offline too, over whichever map is chosen.
 *
 * [remoteStyleId] names the online style the base comes from, when it comes from one.
 */
internal data class MapStylePlan(
    val baseStyle: BaseStyle,
    val remoteStyleId: String? = null,
    val baseRasterTileUrl: String? = null,
    val baseRasterMaxZoom: Int = DEFAULT_RASTER_MAX_ZOOM,
    val showsHikingRoutes: Boolean = false,
    val usesOpenHikesVector: Boolean = false,
    val openHikesVectorPalette: OpenHikesVectorPaletteId? = null,
    val reliefStyle: MapReliefStyle? = null,
    val backdrop: MapBackdrop = MapBackdrop.Default
)

/**
 * An online style draws while a connection is allowed, and also without one once it has drawn this
 * session ([loadedRemoteStyleIds]): MapLibre keeps what it showed. One never drawn shows nothing
 * offline; [MapBasemapCoordinator] then offers the downloaded map in its place. A stored id the
 * catalog does not know draws the default map ([MapStyleCatalog.style]).
 */
internal fun resolveMapStylePlan(
    overlayState: MapOverlayState,
    allowRemoteRequests: Boolean,
    loadedRemoteStyleIds: Set<String>
): MapStylePlan {
    val style = MapStyleCatalog.style(overlayState.mapStyleId)
    val remoteAllowed = allowRemoteRequests || style.id in loadedRemoteStyleIds
    val showsHikingRoutes = overlayState.showsHikingRoutes
    val backdrop = mapBackdropFor(style)
    return when (style.kind) {
        MapStyleKind.OPENHIKES_VECTOR -> MapStylePlan(
            baseStyle = OpenHikesGlyphs.baseStyle,
            showsHikingRoutes = showsHikingRoutes,
            usesOpenHikesVector = true,
            openHikesVectorPalette = style.vectorPalette ?: OpenHikesVectorPaletteId.CARTO_LIGHT,
            reliefStyle = style.reliefStyle,
            backdrop = backdrop
        )

        MapStyleKind.REMOTE_VECTOR_STYLE -> {
            val remoteStyleUrl = style.urlTemplate
            val usableUrl = remoteStyleUrl?.takeIf { remoteAllowed }
            MapStylePlan(
                baseStyle = usableUrl?.let(BaseStyle::Uri) ?: BaseStyle.Empty,
                remoteStyleId = style.id.takeIf { usableUrl != null },
                showsHikingRoutes = showsHikingRoutes,
                backdrop = backdrop
            )
        }

        MapStyleKind.RASTER_TILES -> {
            val template = if (style.id == MapStyleId.OSM_RASTER) {
                OPEN_STREET_MAP_AMBIENT_TILE_TEMPLATE
            } else {
                style.urlTemplate
            }
            val rasterUrl = template?.takeIf { remoteAllowed }
            MapStylePlan(
                // The same base as the OpenHikes maps, so switching between them keeps the style
                // and only swaps layers.
                baseStyle = OpenHikesGlyphs.baseStyle,
                remoteStyleId = style.id.takeIf { rasterUrl != null },
                baseRasterTileUrl = rasterUrl,
                baseRasterMaxZoom = style.maximumZoom,
                showsHikingRoutes = showsHikingRoutes,
                backdrop = backdrop
            )
        }
    }
}

/**
 * Production [TrailMapRenderer] backed by MapLibre Compose.
 */
@Singleton
@Suppress("LongParameterList")
internal class MapLibreTrailMapRenderer @Inject constructor(
    private val clock: OpenHikesClock,
    private val mapNetworkPolicy: MapNetworkPolicy,
    private val basemapTileProvider: OpenHikesBasemapTileProvider,
    private val extrasTileProvider: OpenHikesExtrasTileProvider,
    private val contourTileProviderFactory: OpenHikesReliefContourTileProviderFactory,
    private val waterTileProviderFactory: OpenHikesWaterTileProviderFactory,
    private val labelTileProviderFactory: OpenHikesLabelTileProviderFactory,
    private val pathTileProviderFactory: OpenHikesPathTileProviderFactory,
    private val offlineTileArchives: OfflineTileArchiveSource,
    private val vectorTileArchivesManager: VectorTileArchivesManager,
    private val hikingRoutesTileProvider: HikingRoutesTileProvider,
    private val basemapCoordinator: MapBasemapCoordinator,
    private val missingReliefTiles: MissingReliefTiles,
    private val tileRetries: LiveMapTileRetries,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    mapRuntimeConfigurator: MapRuntimeConfigurator
) : TrailMapRenderer {
    init {
        mapRuntimeConfigurator.ensureConfigured()
    }

    // Wiring only: every overlay, provider, and handler the map needs passes through here once.
    @Suppress("LongMethod")
    @Composable
    override fun Render(
        cameraState: MapCameraState,
        cameraCommand: MapCameraCommand?,
        overlayState: MapOverlayState,
        viewportPadding: PaddingValues,
        interactions: MapInteractionEvents,
        onCameraCommandHandled: (Long) -> Unit,
        highlightState: StateFlow<MapRouteHighlight?>,
        liveRecordingOverlayState: StateFlow<MapRouteOverlay?>,
        modifier: Modifier,
        walkCoverageOverlayState: StateFlow<MapWalkCoverageOverlay?>,
        routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
        routeEditHandlerProvider: () -> RouteEditMapInteractionHandler?,
        trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
        trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler?,
        trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?>,
        trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler?,
        trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
        trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler?,
        communityOverlayState: StateFlow<MapCommunityOverlay?>,
        communityHandlerProvider: () -> CommunityMapInteractionHandler?,
        hikerPositionState: StateFlow<HikerPosition?>,
        hikerTrackingModeState: StateFlow<HikerTrackingMode>,
        cameraFocusPadding: PaddingValues,
        placeMarkerState: StateFlow<MapPlaceMarker?>,
        sheetTopProvider: () -> Float,
        walkTimeLeftState: StateFlow<MapWalkTimeLeft?>,
        isMapCovered: () -> Boolean
    ) {
        val currentInteractions by rememberUpdatedState(interactions)
        val walkTimeLeft = remember(walkTimeLeftState) {
            WalkTimeLeftMapInputs(state = walkTimeLeftState, placement = WalkTimeLeftPlacement())
        }
        val allowRemoteRequests by mapNetworkPolicy.allowsInteractiveMapRequests.collectAsStateWithLifecycle()
        val basemapSession by basemapCoordinator.session.collectAsStateWithLifecycle()
        var isPanLocked by remember { mutableStateOf(false) }
        var mapSizePx by remember { mutableStateOf(IntSize.Zero) }

        LaunchedEffect(allowRemoteRequests) {
            MapConnectivity.mode = if (allowRemoteRequests) {
                ConnectivityMode.Automatic
            } else {
                ConnectivityMode.ForceOffline
            }
        }
        TileRetriesWhileMapIsSeenEffect(tileRetries, isMapCovered)
        val stylePlan = resolveMapStylePlan(
            overlayState = overlayState,
            allowRemoteRequests = allowRemoteRequests,
            loadedRemoteStyleIds = basemapSession.loadedRemoteStyleIds
        )
        val liveSources = rememberOpenHikesLiveSources(
            allowRemoteRequests = allowRemoteRequests,
            offlineTileArchives = offlineTileArchives,
            activeSource = vectorTileArchivesManager.activeSource,
            drawsVector = stylePlan.usesOpenHikesVector,
            reliefStyle = stylePlan.reliefStyle,
            missingReliefTiles = missingReliefTiles
        )
        val details = remember(clock) { MapDetailLoading(clock) }
        val mapState = rememberTrailMapState(
            details = details,
            stylePlan = stylePlan,
            overlayState = overlayState,
            basemapProvider = remember(liveSources.missingTiles) {
                basemapTileProvider.notingIn(liveSources.missingTiles)
            },
            extrasProvider = remember(liveSources.missingTiles) {
                extrasTileProvider.notingIn(liveSources.missingTiles)
            },
            contourTileProviderFactory = contourTileProviderFactory,
            waterTileProviderFactory = waterTileProviderFactory,
            labelTileProviderFactory = labelTileProviderFactory,
            pathTileProviderFactory = pathTileProviderFactory,
            hikingRoutesTileProvider = hikingRoutesTileProvider,
            sourceSpec = liveSources.spec,
            tileRetries = tileRetries,
            libraryLineDispatcher = defaultDispatcher,
            highlightState = highlightState,
            liveRecordingOverlayState = liveRecordingOverlayState,
            walkCoverageOverlayState = walkCoverageOverlayState,
            routeEditOverlayState = routeEditOverlayState,
            trailDraftOverlayState = trailDraftOverlayState,
            communityOverlayState = communityOverlayState,
            hikerPositionState = hikerPositionState,
            walkTimeLeft = walkTimeLeft,
            initialCameraState = cameraState
        )
        HikingRouteSignImagesEffect(mapState = mapState, provider = hikingRoutesTileProvider)
        val stylePlanState = rememberUpdatedState(stylePlan)
        // Raster tiles join the empty base style without reloading it, so no style-loaded event
        // follows. Asking for them proves nothing: a raster style counts as drawn only once the map
        // has settled with every tile it asked for, with a connection allowed.
        LaunchedEffect(mapState, stylePlan.baseRasterTileUrl, allowRemoteRequests) {
            val rasterStyleId = stylePlan.remoteStyleId
            if (allowRemoteRequests && stylePlan.baseRasterTileUrl != null && rasterStyleId != null) {
                mapState.events.awaitCleanMapRender()
                basemapCoordinator.onRemoteStyleDrawn(rasterStyleId)
            }
        }

        BindTrailMapEffects(
            details = details,
            mapState = mapState,
            cameraCommand = cameraCommand,
            allowRemoteRequests = allowRemoteRequests,
            hikerPositionState = hikerPositionState,
            hikerTrackingModeState = hikerTrackingModeState,
            viewportPadding = viewportPadding,
            cameraFocusPadding = cameraFocusPadding,
            mapSizePxProvider = { mapSizePx },
            sheetTopProvider = sheetTopProvider,
            onStyleLoaded = {
                // A remote vector style counts as drawn once it loaded with a connection allowed.
                // A raster style's base is not the remote style, so its load proves nothing: the
                // raster watch above decides for it.
                val plan = stylePlanState.value
                if (plan.baseRasterTileUrl == null) {
                    plan.remoteStyleId?.let(basemapCoordinator::onRemoteStyleDrawn)
                }
            },
            interactions = { currentInteractions },
            onCameraCommandHandled = onCameraCommandHandled
        )

        TrailMapCanvas(
            mapState = mapState,
            viewportPadding = viewportPadding,
            cameraFocusPadding = cameraFocusPadding,
            sheetTopProvider = sheetTopProvider,
            isPanLocked = isPanLocked,
            interactions = { currentInteractions },
            routeEditOverlayState = routeEditOverlayState,
            routeEditHandlerProvider = routeEditHandlerProvider,
            trailDraftOverlayState = trailDraftOverlayState,
            trailDraftHandlerProvider = trailDraftHandlerProvider,
            trailPlacesOverlayState = trailPlacesOverlayState,
            trailPlacesHandlerProvider = trailPlacesHandlerProvider,
            trailPhotosOverlayState = trailPhotosOverlayState,
            trailPhotosHandlerProvider = trailPhotosHandlerProvider,
            communityOverlayState = communityOverlayState,
            communityHandlerProvider = communityHandlerProvider,
            placeMarkerState = placeMarkerState,
            hikerPositionState = hikerPositionState,
            walkTimeLeft = walkTimeLeft,
            onPanLockChanged = { locked -> isPanLocked = locked },
            onMapSizeChanged = { size -> mapSizePx = size },
            modifier = modifier
        )
    }
}

@Composable
@Suppress("LongMethod") // Keep the map overlay draw order together.
private fun TrailMapCanvas(
    mapState: MapState,
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    sheetTopProvider: () -> Float,
    isPanLocked: Boolean,
    interactions: () -> MapInteractionEvents,
    routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
    routeEditHandlerProvider: () -> RouteEditMapInteractionHandler?,
    trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
    trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler?,
    trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?>,
    trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler?,
    trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
    trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler?,
    communityOverlayState: StateFlow<MapCommunityOverlay?>,
    communityHandlerProvider: () -> CommunityMapInteractionHandler?,
    placeMarkerState: StateFlow<MapPlaceMarker?>,
    hikerPositionState: StateFlow<HikerPosition?>,
    walkTimeLeft: WalkTimeLeftMapInputs,
    onPanLockChanged: (Boolean) -> Unit,
    onMapSizeChanged: (IntSize) -> Unit,
    modifier: Modifier = Modifier
) {
    val mapContentDescription = stringResource(R.string.trail_map_content_description)
    val drawing = trailDraftOverlayState.isDrawing()
    val tapOrder = interactions().tapOrder ?: remember { MapTapOrder() }
    MaplibreMap(
        uiOptions = if (drawing) DrawingMapOptions else MapUiOptions.Standard,
        modifier = modifier
            .fillMaxSize()
            .observeMarkerTouches(tapOrder)
            .onSizeChanged(onMapSizeChanged)
            .semantics { contentDescription = mapContentDescription }
            .testTag(OpenHikesTestTags.TRAIL_MAP),
        state = mapState,
        viewportInsets = viewportPadding,
        interactions = createMapInteractions(
            isPanEnabled = !isPanLocked,
            tapOrder = tapOrder,
            onMapTap = { interactions().onMapTap(it) },
            onMapLongPress = { interactions().onMapLongPress(it) }
        ),
        overlay = {
            CommunityInteractiveOverlay(
                tapOrder,
                communityOverlayState,
                communityHandlerProvider,
                viewportPadding,
                cameraFocusPadding,
                sheetTopProvider
            )
            RouteEditInteractiveOverlay(
                mapState = mapState,
                routeEditOverlayState = routeEditOverlayState,
                interactionHandlerProvider = routeEditHandlerProvider,
                onPanLockChanged = onPanLockChanged
            )
            // The drop surface, line and found photos, under the place pins; the stops go over them below.
            TrailDraftInteractiveOverlay(tapOrder, mapState, trailDraftOverlayState, trailDraftHandlerProvider)
            TrailDraftPhotoPinsOverlay(tapOrder, trailDraftOverlayState, trailDraftHandlerProvider)
            TrailPlacesInteractiveOverlay(
                tapOrder = tapOrder,
                mapState = mapState,
                viewportPadding = viewportPadding,
                cameraFocusPadding = cameraFocusPadding,
                sheetTopProvider = sheetTopProvider,
                trailPlacesOverlayState = trailPlacesOverlayState,
                interactionHandlerProvider = trailPlacesHandlerProvider
            )
            TrailDraftStopPinsOverlay(
                tapOrder = tapOrder,
                mapState = mapState,
                trailDraftOverlayState = trailDraftOverlayState,
                interactionHandlerProvider = trailDraftHandlerProvider,
                onPanLockChanged = onPanLockChanged
            )
            TrailPhotosInteractiveOverlay(
                tapOrder = tapOrder,
                trailPhotosOverlayState = trailPhotosOverlayState,
                interactionHandlerProvider = trailPhotosHandlerProvider,
                viewportPadding = viewportPadding,
                cameraFocusPadding = cameraFocusPadding,
                sheetTopProvider = sheetTopProvider
            )
            WalkTimeLeftOverlay(
                mapState = mapState,
                walkTimeLeftState = walkTimeLeft.state,
                hikerPositionState = hikerPositionState,
                placement = walkTimeLeft.placement,
                viewportPadding = viewportPadding,
                cameraFocusPadding = cameraFocusPadding,
                sheetTopProvider = sheetTopProvider
            )
            PlaceMarkerOverlay(placeMarkerState = placeMarkerState)
            if (drawing) TrailDrawingOverlay(mapState, trailDraftHandlerProvider)
        }
    )
}

@Composable
private fun StateFlow<MapTrailDraftOverlay?>.isDrawing(): Boolean {
    val drawing by remember(this) {
        map { it?.drawing == true }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    return drawing
}

/** What the live map's OpenHikes sources are made for, and what those drawn now are missing. */
internal class OpenHikesLiveSources(val spec: OpenHikesVectorSourceSpec, val missingTiles: MissingMapTiles)

/**
 * The live map's OpenHikes sources. They are made anew when the connection comes back only if they
 * were missing something without it ([MissingMapTiles]); ground that stayed drawn stays drawn.
 *
 * The relief is counted apart ([missingReliefTiles]): choosing a map without it takes its sources
 * off, and what they were missing with them, and leaves the others on the map.
 */
@Composable
internal fun rememberOpenHikesLiveSources(
    allowRemoteRequests: Boolean,
    offlineTileArchives: OfflineTileArchiveSource,
    activeSource: StateFlow<VectorTileSource?>,
    drawsVector: Boolean,
    reliefStyle: MapReliefStyle?,
    missingReliefTiles: MissingReliefTiles
): OpenHikesLiveSources {
    val archiveRevision by offlineTileArchives.archiveRevision.collectAsStateWithLifecycle()
    val activeOnlineSource by activeSource.collectAsStateWithLifecycle()
    var previousAllowRemote by remember { mutableStateOf(allowRemoteRequests) }
    var onlineRecoveryGeneration by remember { mutableLongStateOf(0L) }

    val maxZoom = openHikesVectorMaxZoom(activeOnlineSource?.maximumZoom)
    val spec = OpenHikesVectorSourceSpec(
        archiveRevision = archiveRevision,
        onlineRecoveryGeneration = onlineRecoveryGeneration,
        activeBasemapArchive = activeOnlineSource?.basemapArchiveName,
        activeExtrasArchive = activeOnlineSource?.extras?.archiveName,
        basemapMaxZoom = maxZoom,
        extrasMaxZoom = maxZoom
    )
    val missingTiles = remember(spec, drawsVector) { MissingMapTiles() }
    // Put in place here, not in an effect: the new sources may ask for tiles before one runs.
    val missingRelief = remember(spec, reliefStyle) { MissingMapTiles().also { missingReliefTiles.live = it } }

    LaunchedEffect(allowRemoteRequests, missingTiles, missingRelief) {
        if (allowRemoteRequests && !previousAllowRemote) {
            missingTiles.connectionCameBack()
            missingRelief.connectionCameBack()
        }
        previousAllowRemote = allowRemoteRequests
        if (allowRemoteRequests) {
            merge(missingTiles.areDue, missingRelief.areDue).first { it }
            onlineRecoveryGeneration += 1L
        }
    }
    return OpenHikesLiveSources(spec, missingTiles)
}

@Composable
private fun rememberTrailMapState(
    details: MapDetailLoading,
    stylePlan: MapStylePlan,
    overlayState: MapOverlayState,
    basemapProvider: VectorTileProvider,
    extrasProvider: VectorTileProvider,
    contourTileProviderFactory: OpenHikesReliefContourTileProviderFactory,
    waterTileProviderFactory: OpenHikesWaterTileProviderFactory,
    labelTileProviderFactory: OpenHikesLabelTileProviderFactory,
    pathTileProviderFactory: OpenHikesPathTileProviderFactory,
    hikingRoutesTileProvider: HikingRoutesTileProvider,
    sourceSpec: OpenHikesVectorSourceSpec,
    tileRetries: LiveMapTileRetries,
    libraryLineDispatcher: CoroutineDispatcher,
    highlightState: StateFlow<MapRouteHighlight?>,
    liveRecordingOverlayState: StateFlow<MapRouteOverlay?>,
    walkCoverageOverlayState: StateFlow<MapWalkCoverageOverlay?>,
    routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
    trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
    communityOverlayState: StateFlow<MapCommunityOverlay?>,
    hikerPositionState: StateFlow<HikerPosition?>,
    walkTimeLeft: WalkTimeLeftMapInputs,
    initialCameraState: MapCameraState
) = rememberMapState(
    baseStyle = stylePlan.baseStyle,
    initialCameraPosition = initialCameraState.toMapLibreCameraPosition()
) {
    // The hiking routes are cased over a map drawn dark, read like the lines' outline below from
    // the map drawn, never from the phone's theme.
    val hikingRoutesLines = stylePlan.backdrop.hikingRoutesLines()
    if (stylePlan.usesOpenHikesVector) {
        OpenHikesVectorBaseLayers(
            details = details,
            paletteId = stylePlan.openHikesVectorPalette ?: OpenHikesVectorPaletteId.CARTO_LIGHT,
            reliefStyle = stylePlan.reliefStyle,
            distanceUnit = overlayState.distanceUnit,
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            contourTileProviderFactory = contourTileProviderFactory,
            waterTileProviderFactory = waterTileProviderFactory,
            labelTileProviderFactory = labelTileProviderFactory,
            pathTileProviderFactory = pathTileProviderFactory,
            sourceSpec = sourceSpec,
            retries = tileRetries,
            hikingRoutes = hikingRoutesTileProvider.takeIf { stylePlan.showsHikingRoutes },
            hikingRoutesLines = hikingRoutesLines
        )
    }
    stylePlan.baseRasterTileUrl?.let { rasterTileUrl ->
        key(rasterTileUrl, stylePlan.baseRasterMaxZoom) {
            val baseRasterSource = rememberRasterTileSource(
                tiles = listOf(rasterTileUrl),
                tileSize = RASTER_TILE_SIZE
            ) {
                minZoom = RASTER_MIN_ZOOM
                maxZoom = stylePlan.baseRasterMaxZoom
            }
            RasterLayer(
                id = BASE_RASTER_LAYER_ID,
                source = baseRasterSource
            )
        }
    }
    if (stylePlan.showsHikingRoutes && !stylePlan.usesOpenHikesVector) {
        HikingRoutesLayers(provider = hikingRoutesTileProvider, lines = hikingRoutesLines, details = details)
    }
    CountryOutlineLayers(
        outlines = overlayState.countryOutlines,
        backdrop = stylePlan.backdrop
    )
    // Every line whose outline the app picks takes it from the map drawn, here and only here
    // (see `MapLineOutline.kt`), so choosing another map restyles them all.
    val lineOutline = stylePlan.backdrop.lineOutline()
    CommunityFadedRouteLayers(communityOverlayState = communityOverlayState, outline = lineOutline)
    LibraryLineOverlayLayers(overlayState.libraryLines, lineOutline, libraryLineDispatcher)
    CommunityPreviewedRouteLayers(communityOverlayState = communityOverlayState, outline = lineOutline)
    RouteOverlayLayers(routes = overlayState.routes, outline = lineOutline)
    RouteEditOverlayLayers(routeEditOverlayState = routeEditOverlayState, outline = lineOutline)
    TrailDraftOverlayLayers(trailDraftOverlayState = trailDraftOverlayState, outline = lineOutline)
    WalkCoverageOverlayLayers(walkCoverageState = walkCoverageOverlayState, routes = overlayState.routes)
    LiveRecordingRouteLayers(liveOverlayState = liveRecordingOverlayState, outline = lineOutline)
    HighlightMarkerLayers(highlightState = highlightState)
    HikerPositionLayers(hikerPositionState = hikerPositionState)
    WalkTimeLeftShieldLayer(walkTimeLeftState = walkTimeLeft.state, placement = walkTimeLeft.placement)
}

/** The walk's time left as the map draws it, and what its capsule and its shield layer share. */
@Stable
private class WalkTimeLeftMapInputs(val state: StateFlow<MapWalkTimeLeft?>, val placement: WalkTimeLeftPlacement)

@Composable
private fun ObserveVisibleRegionEffect(
    mapState: MapState,
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    mapSizePxProvider: () -> IntSize,
    sheetTopProvider: () -> Float,
    onVisibleRegionChanged: (MapVisibleRegion?) -> Unit
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    val currentViewportPadding by rememberUpdatedState(viewportPadding)
    val currentFocusPadding by rememberUpdatedState(cameraFocusPadding)
    val currentLayoutDirection by rememberUpdatedState(layoutDirection)
    val currentDensity by rememberUpdatedState(density)
    val currentMapSizePxProvider by rememberUpdatedState(mapSizePxProvider)
    val currentSheetTopProvider by rememberUpdatedState(sheetTopProvider)
    val currentOnVisibleRegionChanged by rememberUpdatedState(onVisibleRegionChanged)

    LaunchedEffect(mapState) {
        snapshotFlow {
            // Read cameraPosition and viewport so projection re-runs on pan/zoom/rotate/tilt and
            // when MapLibre's viewport attaches or resizes; the sheet top so a drag re-decides it.
            val camera = mapState.cameraPosition
            val hasViewport = mapState.viewport != null
            val sizePx = currentMapSizePxProvider()
            val sheetTopPx = currentSheetTopProvider()
            val direction = currentLayoutDirection
            val activeDensity = currentDensity
            if (!hasViewport || sizePx.width <= 0 || sizePx.height <= 0) {
                null
            } else {
                val widthDp = with(activeDensity) { sizePx.width.toDp() }
                val heightDp = with(activeDensity) { sizePx.height.toDp() }
                val sheetTopDp = if (sheetTopPx.isFinite()) with(activeDensity) { sheetTopPx.toDp() } else null
                projectVisibleRegion(
                    viewportWidth = widthDp,
                    viewportHeight = heightDp,
                    usablePadding = visibleSearchPadding(
                        viewportPadding = currentViewportPadding,
                        cameraFocusPadding = currentFocusPadding,
                        layoutDirection = direction,
                        viewportHeight = heightDp,
                        sheetTop = sheetTopDp
                    ),
                    layoutDirection = direction,
                    flatNorthUpZoom = camera.zoom.takeIf { camera.bearing == 0.0 && camera.pitch == 0.0 },
                    screenToCoordinate = { dpOffset ->
                        mapState.positionFromScreenLocation(dpOffset)?.toGeoCoordinateOrNull()
                    }
                )
            }
        }
            .distinctUntilChanged()
            .collect { currentOnVisibleRegionChanged(it) }
    }
}

@Composable
private fun BindTrailMapEffects(
    details: MapDetailLoading,
    mapState: MapState,
    cameraCommand: MapCameraCommand?,
    allowRemoteRequests: Boolean,
    hikerPositionState: StateFlow<HikerPosition?>,
    hikerTrackingModeState: StateFlow<HikerTrackingMode>,
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    mapSizePxProvider: () -> IntSize,
    sheetTopProvider: () -> Float,
    onStyleLoaded: () -> Unit,
    interactions: () -> MapInteractionEvents,
    onCameraCommandHandled: (Long) -> Unit
) {
    val currentAllowRemote by rememberUpdatedState(allowRemoteRequests)
    val currentOnStyleLoaded by rememberUpdatedState(onStyleLoaded)
    val currentInteractions by rememberUpdatedState(interactions)
    val layoutDirection = LocalLayoutDirection.current
    // Read when a move starts rather than captured with the command, because the sheet usually
    // settles at its new height in the same frame a route asks to be framed.
    val focusPadding = rememberUpdatedState(cameraFocusPadding.toDpPadding(layoutDirection))

    HikerTrackingEffect(
        mapState = mapState,
        hikerPositionState = hikerPositionState,
        hikerTrackingModeState = hikerTrackingModeState,
        focusPaddingState = focusPadding,
        onUserCameraGesture = { currentInteractions().onUserCameraGesture() }
    )

    ObserveVisibleRegionEffect(
        mapState = mapState,
        viewportPadding = viewportPadding,
        cameraFocusPadding = cameraFocusPadding,
        mapSizePxProvider = mapSizePxProvider,
        sheetTopProvider = sheetTopProvider,
        onVisibleRegionChanged = { currentInteractions().onVisibleRegionChanged(it) }
    )

    LaunchedEffect(mapState) {
        mapState.events
            .filterIsInstance<MapEvent.StyleLoaded>()
            .collect {
                if (currentAllowRemote) {
                    currentOnStyleLoaded()
                }
                currentInteractions().onStyleReady()
            }
    }

    LaunchedEffect(mapState, details) {
        snapshotFlow { mapState.isCameraMoving }.collect { moving ->
            if (!moving) details.onCameraStopped()
        }
    }

    LaunchedEffect(mapState, details) {
        snapshotFlow { mapState.cameraPosition.toMapCameraState() }.collect { camera ->
            if (mapState.isCameraMoving) details.onCameraChanged(camera)
            currentInteractions().onCameraChanged(camera)
        }
    }

    // A framed move's padding is persistent MapLibre camera state, restored with the map's saved
    // state too. When the window changes shape (rotation, a resize, a fold) the padding applied for
    // the old layout no longer fits, so the current focus padding replaces it and what was framed
    // stays framed. Sheet moves alone never reach here: the map keeps its size when the sheet moves.
    LaunchedEffect(mapState) {
        snapshotFlow { mapState.viewport?.size }
            .filterNotNull()
            .distinctUntilChanged()
            .collect {
                val target = focusPadding.value
                if (mapState.cameraPosition.padding != target) {
                    mapState.animateCamera(update = CameraUpdate(padding = target), animation = ApplyAtOnce)
                }
            }
    }

    LaunchedEffect(cameraCommand?.id) {
        val command = cameraCommand ?: return@LaunchedEffect
        moveUnlessTakenOver { executeCameraCommand(mapState, command, focusPadding.value) }
        onCameraCommandHandled(command.id)
    }
}

private suspend fun executeCameraCommand(mapState: MapState, command: MapCameraCommand, focusPadding: DpPadding) {
    if (command is MapCameraCommand.FitBounds && !command.bounds.isSinglePoint) {
        mapState.fitCameraToBounds(
            boundingBox = BoundingBox(
                west = command.bounds.westLon,
                south = command.bounds.southLat,
                east = command.bounds.eastLon,
                north = command.bounds.northLat
            ),
            fit = fitInsideFocus(focusPadding)
        )
        return
    }

    mapState.animateCamera(
        update = command.toCameraUpdate(mapState.cameraPosition, focusPadding),
        animation = CameraAnimation.Ease.Standard
    )
}

private val ApplyAtOnce = CameraAnimation.Ease { duration = Duration.ZERO }

internal const val OPENFREEMAP_LIBERTY_STYLE_URL = MapStyleCatalog.OPENFREEMAP_LIBERTY_STYLE_URL
private const val BASE_RASTER_LAYER_ID = "openhikes-base-raster-tiles"
private const val RASTER_TILE_SIZE = 256
private const val RASTER_MIN_ZOOM = 0
private const val DEFAULT_RASTER_MAX_ZOOM = 19

private const val MIN_LATITUDE = -90.0
private const val MAX_LATITUDE = 90.0

private fun createMapInteractions(
    isPanEnabled: Boolean,
    tapOrder: MapTapOrder,
    onMapTap: (GeoCoordinate) -> Unit,
    onMapLongPress: (GeoCoordinate) -> Unit
): MapInteractions = MapInteractions {
    camera {
        pan {
            enabled = isPanEnabled
        }
    }
    callbacks {
        click {
            onEvent { event ->
                if (!tapOrder.isOvertaken(event.uptimeMillis)) event.position?.toGeoCoordinateOrNull()?.let(onMapTap)
                ClickResult.Pass
            }
        }
        longClick {
            onEvent { event ->
                event.position?.toGeoCoordinateOrNull()?.let(onMapLongPress)
                ClickResult.Pass
            }
        }
    }
}

private fun MapCameraState.toMapLibreCameraPosition(): CameraPosition = CameraPosition(
    center = Position(longitude = center.longitude, latitude = center.latitude),
    zoom = zoom,
    bearing = bearing,
    pitch = pitch
)

private fun CameraPosition.toMapCameraState(): MapCameraState = MapCameraState(
    center = center.toGeoCoordinateOrNull() ?: MapCameraState.DEFAULT_CENTER,
    zoom = zoom.coerceIn(MapCameraState.MIN_ZOOM, MapCameraState.MAX_ZOOM),
    bearing = bearing,
    pitch = pitch
)

internal fun Position.toGeoCoordinateOrNull(): GeoCoordinate? {
    if (!latitude.isFinite() || !longitude.isFinite()) return null
    val clampedLat = latitude.coerceIn(MIN_LATITUDE, MAX_LATITUDE)
    val wrappedLon = RouteGeometry.normalizedLongitude(longitude)
    return GeoCoordinate(latitude = clampedLat, longitude = wrappedLon)
}
