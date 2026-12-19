package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.OPENHIKES_KEPT_MAX_ZOOM
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.ReliefHeights
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.any
import org.maplibre.compose.expressions.dsl.asBoolean
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.lte
import org.maplibre.compose.expressions.dsl.neq
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.BackgroundLayer
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.RasterLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.sources.CustomGeometrySource
import org.maplibre.compose.sources.CustomGeometrySourceOptions
import org.maplibre.compose.sources.CustomVectorTileSource
import org.maplibre.compose.sources.CustomVectorTileSourceOptions
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.VectorTileProvider
import org.maplibre.compose.sources.rememberCustomGeometrySource
import org.maplibre.compose.sources.rememberCustomVectorTileSource
import org.maplibre.compose.sources.rememberRasterTileSource
import org.maplibre.compose.util.MaplibreComposable

private const val OPENHIKES_MIN_ZOOM = 0
private const val OPENHIKES_ONLINE_DEFAULT_MAX_ZOOM = 15
private const val OPENHIKES_OFFLINE_DEFAULT_MAX_ZOOM = 14
private const val OPENHIKES_EXTRAS_MIN_ZOOM = 4
private const val RELIEF_MAX_ZOOM = 15
private const val CONTOUR_BUFFER = 64
private const val CONTOUR_TOLERANCE = 0.25f
private const val BUILDINGS_MIN_ZOOM = 13f
private const val BRIDGE_AREAS_MIN_ZOOM = 12f
private const val PRIMARY_POIS_MIN_ZOOM = 14f
private const val MICRO_POIS_MIN_ZOOM = 15f
private const val PARKS_OPACITY = 0.28f
private const val LANDCOVER_OPACITY = 0.85f
private const val LANDUSE_OPACITY = 0.60f
private const val BUILDINGS_OPACITY = 0.78f
private const val ROAD_CASING_WIDTH_DP = 2.4f
private const val ROAD_WIDTH_DP = 1.5f
private const val BOUNDARY_WIDTH_DP = 1.1f
private const val POI_ICON_SIZE_DP = 16
private const val MICRO_POI_ICON_SIZE_DP = 14
private const val SUMMIT_ICON_SIZE_DP = 11
private const val SUMMITS_MIN_ZOOM = 11f
private const val POI_HALO_WIDTH_DP = 1.5f
private const val BOUNDARY_DASH = 3.0
private const val BOUNDARY_GAP = 2.0
private const val CONTOUR_PLAIN_WIDTH_Z12 = 0.35f
private const val CONTOUR_PLAIN_WIDTH_Z14 = 0.45f
private const val CONTOUR_PLAIN_WIDTH_Z17 = 0.65f
private const val CONTOUR_INDEX_WIDTH_Z12 = 0.60f
private const val CONTOUR_INDEX_WIDTH_Z14 = 0.75f
private const val CONTOUR_INDEX_WIDTH_Z17 = 1.05f
private const val CONTOUR_ZOOM_12 = 12
private const val CONTOUR_ZOOM_14 = 14
private const val CONTOUR_ZOOM_17 = 17
private const val RELIEF_TILE_SIZE = 256

/**
 * Identity key for OpenHikes custom vector tile sources so MapLibre cleanly reloads tiles on
 * offline archive changes, online connectivity recovery, manifest archive moves, or max-zoom shifts.
 */
@Immutable
internal data class OpenHikesVectorSourceSpec(
    val archiveRevision: Long,
    val onlineRecoveryGeneration: Long,
    val activeBasemapArchive: String?,
    val activeExtrasArchive: String?,
    val basemapMaxZoom: Int,
    val extrasMaxZoom: Int
) {
    val reliefRevision: String
        get() = "r${archiveRevision}_g$onlineRecoveryGeneration"
}

/**
 * Computes canonical `(basemapMaxZoom, extrasMaxZoom)` for OpenHikes custom vector sources so
 * MapLibre overzooms z14 offline basemaps natively when zoom-15 Extra Detail archives are absent.
 *
 * With tiles kept near a hike ([keepsTiles]), the offline sources run as deep as the online ones,
 * to [OPENHIKES_KEPT_MAX_ZOOM]: the hiker kept the tiles they read the trail on, and the providers
 * draw that zoom from a shallower tile wherever only that is held.
 */
internal fun resolveOpenHikesVectorZooms(
    allowRemoteRequests: Boolean,
    onlineMaxZoom: Int?,
    offlineBasemapMaxZoom: Int,
    offlineExtrasMaxZoom: Int,
    keepsTiles: Boolean = false
): Pair<Int, Int> = if (allowRemoteRequests) {
    val maxOnline = (onlineMaxZoom ?: OPENHIKES_ONLINE_DEFAULT_MAX_ZOOM)
        .coerceIn(OPENHIKES_EXTRAS_MIN_ZOOM, OPENHIKES_ONLINE_DEFAULT_MAX_ZOOM)
    maxOnline to maxOnline
} else {
    val keptMax = if (keepsTiles) OPENHIKES_KEPT_MAX_ZOOM else 0
    val basemapMax = maxOf(offlineBasemapMaxZoom.takeIf { it > 0 } ?: OPENHIKES_OFFLINE_DEFAULT_MAX_ZOOM, keptMax)
    val extrasMax = maxOf(offlineExtrasMaxZoom.takeIf { it > 0 } ?: basemapMax, keptMax)
    basemapMax to extrasMax.coerceAtLeast(OPENHIKES_EXTRAS_MIN_ZOOM)
}

/**
 * Protomaps schema 4 / OpenHikes `pois` feature `kind` groupings rendered with offline SDF symbols.
 */
internal object OpenHikesPoiStyle {
    val WATER_KINDS: List<String> = listOf("drinking_water", "spring", "water_well", "fountain")
    val TOILET_KINDS: List<String> = listOf("toilets")
    val BENCH_KINDS: List<String> = listOf("bench", "picnic_table")
    val SHELTER_KINDS: List<String> = listOf("shelter", "alpine_hut", "wilderness_hut")
    val VIEWPOINT_KINDS: List<String> = listOf("viewpoint")
    val PEAK_KINDS: List<String> = listOf("peak", "volcano")
    val SADDLE_KINDS: List<String> = listOf("saddle", "mountain_pass")
    val PARKING_KINDS: List<String> = listOf("parking")

    val PRIMARY_KINDS: List<String> =
        WATER_KINDS + TOILET_KINDS + SHELTER_KINDS + VIEWPOINT_KINDS + PARKING_KINDS
    val SUMMIT_KINDS: List<String> = PEAK_KINDS + SADDLE_KINDS
    val MICRO_KINDS: List<String> = BENCH_KINDS
}

private object OpenHikesGroundKinds {
    val FOREST_KINDS: List<String> = listOf("forest", "wood", "trees")
    val MEADOW_KINDS: List<String> = listOf("grass", "meadow", "grassland", "pasture")
    val SCRUB_KINDS: List<String> = listOf("scrub", "shrub", "heath")
    val ROCK_KINDS: List<String> = listOf("barren", "bare_rock", "scree", "rock", "sand")
    val GLACIER_KINDS: List<String> = listOf("glacier", "ice", "snow")
    val FARMLAND_KINDS: List<String> = listOf("farmland", "crop", "orchard", "vineyard")
    val PARK_KINDS: List<String> = listOf("park", "garden", "recreation_ground")
    val RESIDENTIAL_KINDS: List<String> = listOf("residential", "urban_area", "commercial", "industrial", "retail")

    /**
     * Landuse the ground is not filled with: decks, drawn with what is built, and the boundaries of
     * national parks and nature reserves, which are no ground. Filled, they took the forest, rock
     * and ice inside them under one park green; their edges are the extras' to draw
     * ([OpenHikesProtectedAreaEdgeLayers]).
     */
    val NON_GROUND_LANDUSE_KINDS: List<String> =
        listOf("bridge", "pier", "dam", "national_park", "nature_reserve", "protected_area")
}

private object OpenHikesWayKinds {
    val MOTORWAY_KINDS: List<String> = listOf("highway", "motorway", "motorway_link")
    val TRUNK_KINDS: List<String> = listOf("trunk", "trunk_link")
    val PRIMARY_KINDS: List<String> = listOf("primary", "primary_link", "major_road")
    val SECONDARY_KINDS: List<String> = listOf("secondary", "secondary_link")

    /** The basemap files every path, track and flight of steps as a road of this kind. */
    const val PATH_KIND = "path"

    /**
     * The basemap's paths drawn with the roads: a pedestrian street is a street, and a pier a
     * deck. Every other path is drawn by [OpenHikesPathLayers], from the extras where they arrived.
     */
    val ROAD_LIKE_PATH_DETAILS: List<String> = listOf("pedestrian", "pier")
}

/**
 * The OpenHikes styles' layers in the order they are drawn, bottom first. This is the one place
 * that order is set: [OpenHikesVectorBaseLayers] draws each slot in turn, so a new layer goes into
 * the slot it belongs to, or a new slot here.
 *
 * MapLibre places symbols from the top layer down, so a later slot's icons and names also win
 * where two would overlap: a place's name keeps its room over a point's icon or a route's sign.
 * Everything the app draws over the map (hikes, routes being edited, the hiker) is added after
 * these slots and stays on top of them.
 */
internal enum class OpenHikesVectorLayerSlot {
    /** The sea, under everything. */
    BACKGROUND,

    /** Earth, landcover, landuse and parks. */
    GROUND,

    /** Shaded relief, contour lines and their heights, on the terrain styles only. */
    RELIEF,

    /** Lakes, seasonal water, rivers and streams ([OpenHikesWaterLayers]). */
    WATER,

    /**
     * Cliffs, embankments and ridges ([OpenHikesTerrainLineLayers]): over the ground, the relief
     * and the water, and under everything built or walked on, so a road or a path crossing a cliff
     * stays whole, as Carto and iOS draw them.
     */
    TERRAIN_LINES,

    /**
     * The edges of national parks, nature reserves and other protected areas, over the ground, its
     * relief, the water and the cliffs, under everything built and walked
     * ([OpenHikesProtectedAreaEdgeLayers]).
     */
    PROTECTED_AREAS,

    /** Bridge decks, buildings, roads off bridges, and boundaries. */
    BUILT,

    /**
     * Paths, tracks and steps ([OpenHikesPathLayers]), from the extras or, where they are missing,
     * the basemap; then the roads on bridges, which pass over the paths under them.
     */
    PATHS,

    /**
     * Protected areas' names along the inside of their edges ([OpenHikesProtectedAreaNameLayer]):
     * placed after every other name, so they give way to all of them.
     */
    AREA_NAMES,

    /**
     * Names and numbers along roads and paths, main roads' plates, and one-way arrows
     * ([OpenHikesLineLabelLayers]): placed after every slot above them, so they give way to a
     * route's sign, a point's icon and a place's name.
     */
    LINE_LABELS,

    /** The hiking routes and their signs, when shown. */
    HIKING_ROUTES,

    /** Points of interest drawn as icons. */
    POI_ICONS,

    /** Names of places, water, summits, passes and huts ([OpenHikesNameLabelLayers]). */
    NAME_LABELS
}

/**
 * Native MapLibre Compose vector style rendering OpenHikes's Protomaps schema 4 basemap,
 * generation 2 hiking extras, optional on-device Copernicus DEM shaded relief & contour lines,
 * offline-capable POI symbols and place names directly from local `.pmtiles` or
 * `tiles.openhikes.app`, in [OpenHikesVectorLayerSlot]'s order.
 */
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
@MaplibreComposable
internal fun OpenHikesVectorBaseLayers(
    paletteId: OpenHikesVectorPaletteId,
    reliefStyle: MapReliefStyle?,
    distanceUnit: DistanceUnit,
    basemapProvider: VectorTileProvider,
    extrasProvider: VectorTileProvider,
    contourTileProviderFactory: OpenHikesReliefContourTileProviderFactory,
    waterTileProviderFactory: OpenHikesWaterTileProviderFactory,
    labelTileProviderFactory: OpenHikesLabelTileProviderFactory,
    pathTileProviderFactory: OpenHikesPathTileProviderFactory,
    sourceSpec: OpenHikesVectorSourceSpec,
    hikingRoutes: HikingRoutesTileProvider? = null,
    hikingRoutesLines: HikingRoutesLinePlan = HikingRoutesRenderPlan.linesOver(mapIsDark = false)
) {
    val palette = openHikesVectorPaletteFor(paletteId)
    val labelSpec = rememberOpenHikesLabelSpec(distanceUnit)

    key(sourceSpec) {
        val basemapSource = rememberCustomVectorTileSource(
            options = CustomVectorTileSourceOptions {
                minZoom = OPENHIKES_MIN_ZOOM
                maxZoom = sourceSpec.basemapMaxZoom
            },
            provider = basemapProvider
        )
        val extrasSource = rememberCustomVectorTileSource(
            options = CustomVectorTileSourceOptions {
                minZoom = OPENHIKES_EXTRAS_MIN_ZOOM
                maxZoom = sourceSpec.extrasMaxZoom
            },
            provider = extrasProvider
        )
        val labelSource = rememberOpenHikesLabelSource(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            sourceSpec = sourceSpec,
            labelSpec = labelSpec,
            labelTileProviderFactory = labelTileProviderFactory
        )
        val pathSource = rememberOpenHikesPathSource(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            sourceSpec = sourceSpec,
            pathTileProviderFactory = pathTileProviderFactory
        )
        val waterBinding = rememberOpenHikesWaterSource(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            sourceSpec = sourceSpec,
            waterTileProviderFactory = waterTileProviderFactory
        )
        for (slot in OpenHikesVectorLayerSlot.entries) {
            when (slot) {
                OpenHikesVectorLayerSlot.BACKGROUND -> BackgroundLayer(
                    id = "openhikes-bg-water",
                    color = const(palette.water)
                )
                OpenHikesVectorLayerSlot.GROUND -> OpenHikesGroundLayers(
                    basemapSource = basemapSource,
                    extrasSource = extrasSource,
                    palette = palette
                )
                OpenHikesVectorLayerSlot.RELIEF -> if (reliefStyle != null) {
                    OpenHikesReliefLayers(
                        reliefStyle = reliefStyle,
                        distanceUnit = distanceUnit,
                        palette = palette,
                        sourceSpec = sourceSpec,
                        contourTileProviderFactory = contourTileProviderFactory
                    )
                }
                OpenHikesVectorLayerSlot.WATER -> OpenHikesWaterLayers(
                    waterSource = waterBinding.first,
                    waterProvider = waterBinding.second,
                    maxZoom = sourceSpec.basemapMaxZoom,
                    palette = palette
                )
                OpenHikesVectorLayerSlot.TERRAIN_LINES -> OpenHikesTerrainLineLayers(
                    cliffSource = pathSource,
                    extrasSource = extrasSource,
                    palette = palette
                )
                OpenHikesVectorLayerSlot.PROTECTED_AREAS -> OpenHikesProtectedAreaEdgeLayers(
                    source = extrasSource,
                    palette = palette
                )
                OpenHikesVectorLayerSlot.BUILT -> OpenHikesBuiltLayers(basemapSource = basemapSource, palette = palette)
                OpenHikesVectorLayerSlot.PATHS -> {
                    OpenHikesPathLayers(source = pathSource, palette = palette)
                    OpenHikesBasemapRoadLayers(source = basemapSource, palette = palette, onBridges = true)
                }
                OpenHikesVectorLayerSlot.AREA_NAMES -> OpenHikesProtectedAreaNameLayer(
                    source = labelSource,
                    palette = palette
                )
                OpenHikesVectorLayerSlot.LINE_LABELS -> OpenHikesLineLabelLayers(
                    labelSource = labelSource,
                    extrasSource = extrasSource,
                    palette = palette
                )
                OpenHikesVectorLayerSlot.HIKING_ROUTES -> hikingRoutes?.let {
                    HikingRoutesLayers(provider = it, lines = hikingRoutesLines)
                }
                OpenHikesVectorLayerSlot.POI_ICONS -> {
                    OpenHikesPoiLayers(source = basemapSource, idPrefix = "openhikes-basemap-pois", palette = palette)
                    OpenHikesPoiLayers(source = extrasSource, idPrefix = "openhikes-extras-pois", palette = palette)
                    OpenHikesSummitLayer(
                        source = basemapSource,
                        idPrefix = "openhikes-basemap-pois",
                        minZoom = SUMMITS_MIN_ZOOM,
                        palette = palette
                    )
                    OpenHikesSummitLayer(
                        source = extrasSource,
                        idPrefix = "openhikes-extras-pois",
                        minZoom = PRIMARY_POIS_MIN_ZOOM,
                        palette = palette
                    )
                }
                OpenHikesVectorLayerSlot.NAME_LABELS -> OpenHikesNameLabelLayers(
                    source = labelSource,
                    palette = palette
                )
            }
        }
    }
}

@Composable
private fun rememberOpenHikesWaterSource(
    basemapProvider: VectorTileProvider,
    extrasProvider: VectorTileProvider,
    sourceSpec: OpenHikesVectorSourceSpec,
    waterTileProviderFactory: OpenHikesWaterTileProviderFactory
): Pair<CustomVectorTileSource, OpenHikesWaterTileProvider> {
    val waterExtrasMinZoom = maxOf(OPENHIKES_EXTRAS_MIN_ZOOM, OpenHikesWaterRenderPlan.RIVER_MIN_ZOOM)
    val waterProvider = remember(
        basemapProvider,
        extrasProvider,
        waterExtrasMinZoom,
        sourceSpec,
        waterTileProviderFactory
    ) {
        waterTileProviderFactory.create(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMinZoom = waterExtrasMinZoom,
            extrasMaxZoom = sourceSpec.extrasMaxZoom
        )
    }
    val waterSource = rememberCustomVectorTileSource(
        options = CustomVectorTileSourceOptions {
            minZoom = OPENHIKES_MIN_ZOOM
            maxZoom = sourceSpec.basemapMaxZoom
        },
        provider = waterProvider
    )
    return waterSource to waterProvider
}

@Composable
@MaplibreComposable
private fun OpenHikesGroundLayers(
    basemapSource: VectorSource,
    extrasSource: VectorSource,
    palette: OpenHikesVectorPalette
) {
    FillLayer(
        id = "openhikes-earth",
        source = basemapSource,
        sourceLayer = "earth",
        color = const(palette.earth)
    )
    FillLayer(
        id = "openhikes-landcover",
        source = basemapSource,
        sourceLayer = "landcover",
        color = switch(
            input = feature["kind"],
            case(label = OpenHikesGroundKinds.FOREST_KINDS, output = const(palette.forest)),
            case(label = OpenHikesGroundKinds.MEADOW_KINDS, output = const(palette.meadow)),
            case(label = OpenHikesGroundKinds.SCRUB_KINDS, output = const(palette.scrub)),
            case(label = OpenHikesGroundKinds.ROCK_KINDS, output = const(palette.bareRock)),
            case(label = OpenHikesGroundKinds.GLACIER_KINDS, output = const(palette.glacier)),
            case(label = OpenHikesGroundKinds.FARMLAND_KINDS, output = const(palette.farmland)),
            fallback = const(palette.meadow)
        ),
        opacity = const(LANDCOVER_OPACITY)
    )
    FillLayer(
        id = "openhikes-landuse",
        source = basemapSource,
        sourceLayer = "landuse",
        filter = switch(
            input = feature["kind"],
            case(label = OpenHikesGroundKinds.NON_GROUND_LANDUSE_KINDS, output = const(false)),
            fallback = const(true)
        ),
        color = switch(
            input = feature["kind"],
            case(label = OpenHikesGroundKinds.PARK_KINDS, output = const(palette.parks)),
            case(label = OpenHikesGroundKinds.RESIDENTIAL_KINDS, output = const(palette.residential)),
            case(label = OpenHikesGroundKinds.FOREST_KINDS, output = const(palette.forest)),
            case(label = OpenHikesGroundKinds.FARMLAND_KINDS, output = const(palette.farmland)),
            fallback = const(palette.landuse)
        ),
        opacity = const(LANDUSE_OPACITY)
    )
    FillLayer(
        id = "openhikes-extras-parks",
        source = extrasSource,
        sourceLayer = "parks",
        color = const(palette.parks),
        opacity = const(PARKS_OPACITY)
    )
}

@Composable
@MaplibreComposable
private fun OpenHikesReliefLayers(
    reliefStyle: MapReliefStyle,
    distanceUnit: DistanceUnit,
    palette: OpenHikesVectorPalette,
    sourceSpec: OpenHikesVectorSourceSpec,
    contourTileProviderFactory: OpenHikesReliefContourTileProviderFactory
) {
    OpenHikesReliefShadingLayer(reliefStyle = reliefStyle, revision = sourceSpec.reliefRevision)
    OpenHikesReliefContourLayers(
        distanceUnit = distanceUnit,
        palette = palette,
        revision = sourceSpec.reliefRevision,
        contourTileProviderFactory = contourTileProviderFactory
    )
    OpenHikesReliefContourLabelsLayer(
        reliefStyle = reliefStyle,
        distanceUnit = distanceUnit,
        revision = sourceSpec.reliefRevision
    )
}

@Composable
@MaplibreComposable
private fun OpenHikesReliefShadingLayer(reliefStyle: MapReliefStyle, revision: String) {
    val shadingUrl = OpenHikesReliefResourceProvider.shadingUrlTemplate(style = reliefStyle, revision = revision)
    key(shadingUrl) {
        val shadingSource = rememberRasterTileSource(tiles = listOf(shadingUrl), tileSize = RELIEF_TILE_SIZE) {
            minZoom = ReliefHeights.MINIMUM_ZOOM
            maxZoom = RELIEF_MAX_ZOOM
        }
        RasterLayer(
            id = "openhikes-relief-shading",
            source = shadingSource,
            minZoom = ReliefHeights.MINIMUM_ZOOM.toFloat()
        )
    }
}

@Composable
@MaplibreComposable
private fun OpenHikesReliefContourLayers(
    distanceUnit: DistanceUnit,
    palette: OpenHikesVectorPalette,
    revision: String,
    contourTileProviderFactory: OpenHikesReliefContourTileProviderFactory
) {
    key(revision, distanceUnit) {
        val contourProvider = remember(distanceUnit, contourTileProviderFactory) {
            contourTileProviderFactory.create(distanceUnit)
        }
        val contourSource = rememberCustomGeometrySource(
            options = CustomGeometrySourceOptions {
                minZoom = OpenHikesReliefContourSpec.CONTOURS_MIN_ZOOM
                maxZoom = OpenHikesReliefContourSpec.CONTOURS_MAX_ZOOM
                buffer = CONTOUR_BUFFER
                tolerance = CONTOUR_TOLERANCE
                clip = true
            },
            provider = contourProvider
        )
        ContourTileInvalidationEffect(
            contourSource = contourSource,
            contourProvider = contourProvider
        )
        ContourLineLayer(
            id = "openhikes-relief-contours-plain",
            source = contourSource,
            kind = OpenHikesReliefContourTileProvider.KIND_PLAIN,
            color = palette.contourLine,
            opacity = palette.contourPlainAlpha,
            widthsDp = Triple(CONTOUR_PLAIN_WIDTH_Z12, CONTOUR_PLAIN_WIDTH_Z14, CONTOUR_PLAIN_WIDTH_Z17)
        )
        ContourLineLayer(
            id = "openhikes-relief-contours-index",
            source = contourSource,
            kind = OpenHikesReliefContourTileProvider.KIND_INDEX,
            color = palette.contourLine,
            opacity = palette.contourIndexAlpha,
            widthsDp = Triple(CONTOUR_INDEX_WIDTH_Z12, CONTOUR_INDEX_WIDTH_Z14, CONTOUR_INDEX_WIDTH_Z17)
        )
    }
}

@Composable
@MaplibreComposable
private fun ContourLineLayer(
    id: String,
    source: CustomGeometrySource,
    kind: String,
    color: Color,
    opacity: Float,
    widthsDp: Triple<Float, Float, Float>
) {
    LineLayer(
        id = id,
        source = source,
        minZoom = OpenHikesReliefContourSpec.CONTOURS_MIN_ZOOM.toFloat(),
        filter = switch(
            input = feature[OpenHikesReliefContourTileProvider.CONTOUR_KIND_PROPERTY],
            case(label = kind, output = const(true)),
            fallback = const(false)
        ),
        color = const(color),
        opacity = const(opacity),
        width = interpolate(
            type = linear(),
            input = zoom(),
            CONTOUR_ZOOM_12 to const(widthsDp.first.dp),
            CONTOUR_ZOOM_14 to const(widthsDp.second.dp),
            CONTOUR_ZOOM_17 to const(widthsDp.third.dp)
        ),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round)
    )
}

@Composable
private fun ContourTileInvalidationEffect(
    contourSource: CustomGeometrySource,
    contourProvider: OpenHikesReliefContourTileProvider
) {
    val mapState = LocalMapState.current
    LaunchedEffect(mapState, contourSource, contourProvider) {
        val activeMap = mapState ?: return@LaunchedEffect
        contourProvider.collectInvalidations(
            isTileVisible = { tile ->
                val viewport = activeMap.viewport
                viewport == null ||
                    OpenHikesReliefContourSpec.isTileVisibleInViewport(
                        tile = tile,
                        cameraZoom = viewport.cameraPosition.zoom,
                        visibleBounds = viewport.visibleBounds
                    )
            },
            onInvalidate = { tile ->
                activeMap.style.sources[contourSource]?.invalidateTile(tile)
            }
        )
    }
}

@Composable
@MaplibreComposable
private fun OpenHikesReliefContourLabelsLayer(
    reliefStyle: MapReliefStyle,
    distanceUnit: DistanceUnit,
    revision: String
) {
    val labelsUrl = OpenHikesReliefResourceProvider.contourLabelsUrlTemplate(
        style = reliefStyle,
        distanceUnit = distanceUnit,
        revision = revision
    )
    for (band in OpenHikesReliefContourSpec.labelZoomBands) {
        key(labelsUrl, band.canonicalZoom) {
            val labelsSource = rememberRasterTileSource(
                tiles = listOf(labelsUrl),
                tileSize = OpenHikesReliefContourSpec.CONTOUR_TILE_SIZE
            ) {
                minZoom = band.canonicalZoom
                maxZoom = band.canonicalZoom
            }
            RasterLayer(
                id = "openhikes-relief-contour-labels-z${band.canonicalZoom}",
                source = labelsSource,
                minZoom = band.layerMinZoom,
                maxZoom = band.layerMaxZoom,
                fadeDuration = const(0.milliseconds)
            )
        }
    }
}

@Composable
@MaplibreComposable
private fun OpenHikesBuiltLayers(basemapSource: VectorSource, palette: OpenHikesVectorPalette) {
    FillLayer(
        id = "openhikes-bridge-areas",
        source = basemapSource,
        sourceLayer = "landuse",
        minZoom = BRIDGE_AREAS_MIN_ZOOM,
        filter = switch(
            input = feature["kind"],
            case(label = "bridge", output = const(true)),
            fallback = const(false)
        ),
        color = const(palette.bridgeArea)
    )
    FillLayer(
        id = "openhikes-buildings",
        source = basemapSource,
        sourceLayer = "buildings",
        minZoom = BUILDINGS_MIN_ZOOM,
        color = const(palette.buildings),
        opacity = const(BUILDINGS_OPACITY)
    )
    OpenHikesBasemapRoadLayers(source = basemapSource, palette = palette, onBridges = false)
    LineLayer(
        id = "openhikes-boundaries",
        source = basemapSource,
        sourceLayer = "boundaries",
        color = const(palette.boundaries),
        width = const(BOUNDARY_WIDTH_DP.dp),
        dasharray = const(listOf<Number>(BOUNDARY_DASH, BOUNDARY_GAP))
    )
}

/**
 * The basemap's roads on the ground and in tunnels ([onBridges] `false`, under the paths), or on
 * bridges ([onBridges] `true`, over them), so a path passing under a road bridge is not drawn
 * across its deck as though it crossed the road, while a footbridge still crosses over a road.
 */
@Composable
@MaplibreComposable
private fun OpenHikesBasemapRoadLayers(source: VectorSource, palette: OpenHikesVectorPalette, onBridges: Boolean) {
    // A path is drawn once, by OpenHikesPathLayers, never as a cased road under its dashes.
    val isRoad = any(
        feature["kind"].asString(const("")) neq const(OpenHikesWayKinds.PATH_KIND),
        switch(
            input = feature["kind_detail"].asString(const("")),
            case(label = OpenHikesWayKinds.ROAD_LIKE_PATH_DETAILS, output = const(true)),
            fallback = const(false)
        )
    )
    val filter = all(isRoad, feature["is_bridge"].asBoolean(const(false)) eq const(onBridges))
    val idPrefix = if (onBridges) "openhikes-road-bridges" else "openhikes-roads"
    LineLayer(
        id = "$idPrefix-casing",
        source = source,
        sourceLayer = "roads",
        filter = filter,
        color = const(palette.roadCasing),
        width = const(ROAD_CASING_WIDTH_DP.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = idPrefix,
        source = source,
        sourceLayer = "roads",
        filter = filter,
        color = switch(
            input = feature["kind"],
            case(label = OpenHikesWayKinds.MOTORWAY_KINDS, output = const(palette.motorway)),
            case(label = OpenHikesWayKinds.TRUNK_KINDS, output = const(palette.trunkRoad)),
            case(label = OpenHikesWayKinds.PRIMARY_KINDS, output = const(palette.primaryRoad)),
            case(label = OpenHikesWayKinds.SECONDARY_KINDS, output = const(palette.secondaryRoad)),
            fallback = const(palette.roadSurface)
        ),
        width = const(ROAD_WIDTH_DP.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round)
    )
}

@Composable
@MaplibreComposable
private fun OpenHikesPoiLayers(source: VectorSource, idPrefix: String, palette: OpenHikesVectorPalette) {
    val primarySize = DpSize(POI_ICON_SIZE_DP.dp, POI_ICON_SIZE_DP.dp)
    val microSize = DpSize(MICRO_POI_ICON_SIZE_DP.dp, MICRO_POI_ICON_SIZE_DP.dp)
    val waterIcon = image(openHikesIconPainter(OpenHikesIcons.PoiWater), size = primarySize, drawAsSdf = true)
    val toiletsIcon = image(openHikesIconPainter(OpenHikesIcons.PoiToilets), size = primarySize, drawAsSdf = true)
    val shelterIcon = image(openHikesIconPainter(OpenHikesIcons.PoiShelter), size = primarySize, drawAsSdf = true)
    val viewpointIcon = image(openHikesIconPainter(OpenHikesIcons.PoiViewpoint), size = primarySize, drawAsSdf = true)
    val parkingIcon = image(openHikesIconPainter(OpenHikesIcons.PoiParking), size = primarySize, drawAsSdf = true)
    val benchIcon = image(openHikesIconPainter(OpenHikesIcons.PoiBench), size = microSize, drawAsSdf = true)

    SymbolLayer(
        id = "$idPrefix-primary",
        source = source,
        sourceLayer = "pois",
        minZoom = PRIMARY_POIS_MIN_ZOOM,
        filter = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.PRIMARY_KINDS, output = const(true)),
            fallback = const(false)
        ),
        iconImage = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.WATER_KINDS, output = waterIcon),
            case(label = OpenHikesPoiStyle.TOILET_KINDS, output = toiletsIcon),
            case(label = OpenHikesPoiStyle.SHELTER_KINDS, output = shelterIcon),
            case(label = OpenHikesPoiStyle.VIEWPOINT_KINDS, output = viewpointIcon),
            case(label = OpenHikesPoiStyle.PARKING_KINDS, output = parkingIcon),
            fallback = waterIcon
        ),
        iconColor = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.WATER_KINDS, output = const(palette.poiWater)),
            case(label = OpenHikesPoiStyle.TOILET_KINDS, output = const(palette.poiToilets)),
            case(label = OpenHikesPoiStyle.SHELTER_KINDS, output = const(palette.poiShelter)),
            case(label = OpenHikesPoiStyle.VIEWPOINT_KINDS, output = const(palette.poiViewpoint)),
            case(label = OpenHikesPoiStyle.PARKING_KINDS, output = const(palette.poiParking)),
            fallback = const(palette.poiWater)
        ),
        iconHaloColor = const(palette.poiHalo),
        iconHaloWidth = const(POI_HALO_WIDTH_DP.dp)
    )
    SymbolLayer(
        id = "$idPrefix-micro",
        source = source,
        sourceLayer = "pois",
        minZoom = MICRO_POIS_MIN_ZOOM,
        filter = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.MICRO_KINDS, output = const(true)),
            fallback = const(false)
        ),
        iconImage = benchIcon,
        iconColor = const(palette.poiBench),
        iconHaloColor = const(palette.poiHalo),
        iconHaloWidth = const(POI_HALO_WIDTH_DP.dp)
    )
}

/**
 * Summits and passes, each with its own mark, from the zoom their names are written at
 * ([app.openhikes.core.common.vectortile.OpenHikesLabelCategory]) or the archive's later one: a
 * summit's name always stands under its triangle. The extras archive carries the smaller summits
 * too, without names and from zoom 11 on: those wait for zoom 14, as the other marks do, rather
 * than scatter nameless triangles over the mountains.
 */
@Composable
@MaplibreComposable
private fun OpenHikesSummitLayer(
    source: VectorSource,
    idPrefix: String,
    minZoom: Float,
    palette: OpenHikesVectorPalette
) {
    val summitSize = DpSize(SUMMIT_ICON_SIZE_DP.dp, SUMMIT_ICON_SIZE_DP.dp)
    val peakIcon = image(openHikesIconPainter(OpenHikesIcons.PoiPeak), size = summitSize, drawAsSdf = true)
    val saddleIcon = image(openHikesIconPainter(OpenHikesIcons.PoiSaddle), size = summitSize, drawAsSdf = true)
    SymbolLayer(
        id = "$idPrefix-summits",
        source = source,
        sourceLayer = "pois",
        minZoom = minZoom,
        filter = all(
            switch(
                input = feature["kind"],
                case(label = OpenHikesPoiStyle.SUMMIT_KINDS, output = const(true)),
                fallback = const(false)
            ),
            feature["min_zoom"].asNumber(const(0f)) lte zoom()
        ),
        iconImage = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.SADDLE_KINDS, output = saddleIcon),
            fallback = peakIcon
        ),
        iconColor = const(palette.labelLandmark),
        iconHaloColor = const(palette.poiHalo),
        iconHaloWidth = const(POI_HALO_WIDTH_DP.dp),
        // The mark belongs to the name written under it, placed first in a higher slot: it is
        // drawn wherever that name is, rather than lost to it.
        iconAllowOverlap = const(true)
    )
}
