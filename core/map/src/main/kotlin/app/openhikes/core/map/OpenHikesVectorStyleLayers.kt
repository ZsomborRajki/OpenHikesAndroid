package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.vectortile.OpenHikesIconTurn
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.ReliefHeights
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.lte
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
private const val BUILDINGS_MIN_ZOOM = 14f
private const val BUILDINGS_OUTLINE_MIN_ZOOM = 15f
private const val BUILDINGS_OUTLINE_WIDTH_DP = 0.5f
private const val BRIDGE_AREAS_MIN_ZOOM = 12f
internal const val PRIMARY_POIS_MIN_ZOOM = 14f
private const val PARKS_OPACITY = 0.28f
private const val LANDCOVER_OPACITY = 0.85f
private const val LANDUSE_OPACITY = 0.68f
private const val BUILDINGS_OPACITY = 0.82f
private const val BOUNDARY_WIDTH_DP = 1.1f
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
 * offline archive changes, manifest archive moves, max-zoom shifts, or a connection that came back
 * after tiles were missing ([MissingMapTiles]). Losing or regaining a connection alone leaves it as
 * it is: a new key takes every tile off the screen.
 */
@Immutable
internal data class OpenHikesVectorSourceSpec(
    val archiveRevision: Long,
    val onlineRecoveryGeneration: Long,
    val activeBasemapArchive: String?,
    val activeExtrasArchive: String?,
    val basemapMaxZoom: Int,
    val extrasMaxZoom: Int,
    /** Whether these are the sources of a picture drawn once, not of the live map. */
    val isPicture: Boolean = false
) {
    /**
     * Names this set of sources in the relief's tile addresses, which is all that
     * [OpenHikesReliefResourceProvider] sees of who asks.
     */
    val reliefRevision: String
        get() = (if (isPicture) PICTURE_RELIEF_MARK else "") + "r${archiveRevision}_g$onlineRecoveryGeneration"

    companion object {
        /** What a [reliefRevision] of a picture's sources has and one of the live map's never does. */
        const val PICTURE_RELIEF_MARK = "picture-"
    }
}

/**
 * The deepest zoom the live map asks the OpenHikes sources for, with a connection or without: the
 * providers draw it from a shallower tile wherever only that is held.
 */
internal fun openHikesVectorMaxZoom(serverMaxZoom: Int?): Int = (serverMaxZoom ?: OPENHIKES_ONLINE_DEFAULT_MAX_ZOOM)
    .coerceIn(OPENHIKES_EXTRAS_MIN_ZOOM, OPENHIKES_ONLINE_DEFAULT_MAX_ZOOM)

/**
 * Computes canonical `(basemapMaxZoom, extrasMaxZoom)` for the sources of a picture of the map,
 * drawn once with the connection as it is: with none, MapLibre overzooms z14 offline basemaps
 * natively when zoom-15 Extra Detail archives are absent.
 */
internal fun resolveOpenHikesVectorZooms(
    allowRemoteRequests: Boolean,
    onlineMaxZoom: Int?,
    offlineBasemapMaxZoom: Int,
    offlineExtrasMaxZoom: Int
): Pair<Int, Int> = if (allowRemoteRequests) {
    val maxOnline = openHikesVectorMaxZoom(onlineMaxZoom)
    maxOnline to maxOnline
} else {
    val basemapMax = offlineBasemapMaxZoom.takeIf { it > 0 } ?: OPENHIKES_OFFLINE_DEFAULT_MAX_ZOOM
    val extrasMax = offlineExtrasMaxZoom.takeIf { it > 0 } ?: basemapMax
    basemapMax to extrasMax.coerceAtLeast(OPENHIKES_EXTRAS_MIN_ZOOM)
}

/**
 * Protomaps schema 4 / OpenHikes `pois` feature `kind` groupings rendered with offline SDF symbols.
 */
internal object OpenHikesPoiStyle {
    val WATER_KINDS: List<String> = listOf("drinking_water", "spring", "water_well", "fountain")
    val TOILET_KINDS: List<String> = listOf("toilets")
    val SHELTER_KINDS: List<String> = listOf("shelter", "alpine_hut", "wilderness_hut")
    val VIEWPOINT_KINDS: List<String> = listOf("viewpoint")
    val PEAK_KINDS: List<String> = listOf("peak", "volcano")
    val SADDLE_KINDS: List<String> = listOf("saddle", "mountain_pass")
    val CAMP_KINDS: List<String> = listOf("camp_site", "caravan_site")
    val HOSPITAL_KINDS: List<String> = listOf("hospital", "clinic", "doctors")
    val TRANSIT_STATION_KINDS: List<String> =
        listOf("station", "halt", "tram_stop", "bus_station", "subway_entrance", "ferry_terminal")

    val PRIMARY_KINDS: List<String> =
        WATER_KINDS + TOILET_KINDS + SHELTER_KINDS + VIEWPOINT_KINDS +
            CAMP_KINDS + HOSPITAL_KINDS + TRANSIT_STATION_KINDS
    val SUMMIT_KINDS: List<String> = PEAK_KINDS + SADDLE_KINDS
}

private object OpenHikesGroundKinds {
    val FOREST_KINDS: List<String> = listOf("forest", "wood", "trees")
    val MEADOW_KINDS: List<String> = listOf("grass", "meadow", "grassland", "pasture", "village_green", "garden")
    val SCRUB_KINDS: List<String> = listOf("scrub", "shrub")
    val HEATH_KINDS: List<String> = listOf("heath")
    val ROCK_KINDS: List<String> = listOf("barren", "bare_rock", "scree", "shingle", "rock")
    val GLACIER_KINDS: List<String> = listOf("glacier", "ice", "snow", "ice_rink")
    val FARMLAND_KINDS: List<String> = listOf("farmland", "crop", "greenhouse_horticulture")
    val FARMYARD_KINDS: List<String> = listOf("farmyard")
    val ORCHARD_KINDS: List<String> = listOf("orchard", "vineyard", "plant_nursery", "allotments")
    val PARK_KINDS: List<String> = listOf("park")
    val RESIDENTIAL_KINDS: List<String> = listOf("residential", "urban_area")
    val COMMERCIAL_KINDS: List<String> = listOf("commercial")
    val RETAIL_KINDS: List<String> = listOf("retail")
    val INDUSTRIAL_KINDS: List<String> =
        listOf("industrial", "railway", "works", "wastewater_plant", "water_works", "power")
    val CEMETERY_KINDS: List<String> = listOf("cemetery", "grave_yard")
    val CAMPUS_KINDS: List<String> = listOf("hospital", "school", "university", "college", "kindergarten")
    val PITCH_KINDS: List<String> = listOf("pitch", "track")
    val RECREATION_KINDS: List<String> =
        listOf("playground", "stadium", "sports_centre", "fitness_station", "recreation_ground", "dog_park")
    val CAMP_KINDS: List<String> = listOf("golf_course", "miniature_golf", "camp_site", "caravan_site", "picnic_site")
    val PEDESTRIAN_KINDS: List<String> = listOf("pedestrian", "platform")
    val PARKING_KINDS: List<String> = listOf("parking")
    val BEACH_KINDS: List<String> = listOf("beach", "shoal", "sand")
    val WETLAND_KINDS: List<String> = listOf("wetland", "mud", "marsh", "bog", "swamp")
    val QUARRY_KINDS: List<String> = listOf("quarry")
    val EXCLUDED_BUILDING_KINDS: List<String> = listOf("building_part", "address")

    /**
     * Landuse the ground is not filled with: decks, drawn with what is built, and the boundaries of
     * national parks and nature reserves, which are no ground. Filled, they took the forest, rock
     * and ice inside them under one park green; their edges are the extras' to draw
     * ([OpenHikesProtectedAreaEdgeLayers]).
     */
    val NON_GROUND_LANDUSE_KINDS: List<String> =
        listOf("bridge", "pier", "dam", "national_park", "nature_reserve", "protected_area")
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
 *
 * [icons] is the turn of the Carto points whose icons the slot draws, if any.
 */
internal enum class OpenHikesVectorLayerSlot(val icons: OpenHikesIconTurn? = null) {
    /**
     * What shows where no tile has drawn anything, under everything. Not the sea: that is a water
     * polygon at every zoom, and ground with no map must not look like a lake.
     */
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
     * Trees and tree rows, then paths, tracks and steps ([OpenHikesPathLayers]) from the extras
     * or the basemap. Roads on bridges pass over the paths under them.
     */
    PATHS,

    /**
     * Trail signs, map boards and bins before Carto's own zoom for them
     * ([OpenHikesIconTurn.EARLY]): placed after every other symbol, as iOS places them, so a
     * guidepost never costs the map a name.
     */
    EARLY_ICONS(icons = OpenHikesIconTurn.EARLY),

    /**
     * House numbers and building names ([OpenHikesAddressLabelLayers]): placed after every symbol
     * above them, so they only fill the room left.
     */
    ADDRESSES,

    /**
     * Protected areas' names along the inside of their edges ([OpenHikesProtectedAreaNameLayer]):
     * placed after every other name but house numbers and building names, so they give way to the rest.
     */
    AREA_NAMES,

    /** Names of everyday points, then benches and gates in whatever room is left. */
    DETAILS(icons = OpenHikesIconTurn.LOW),

    /** A business keeps its icon ahead of its name, leaving street names and route signs clear. */
    DETAIL_ICONS(icons = OpenHikesIconTurn.MAIN),

    /**
     * Names and numbers along roads and paths, main roads' plates, and one-way arrows
     * ([OpenHikesLineLabelLayers]): placed after every slot above them, so they give way to a
     * route's sign, a trail landmark's icon and a place's name.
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
 *
 * [retries] ask again for the live map's tiles that failed. A picture of the map, which is drawn
 * once and has to hear that a tile failed, has none.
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
    retries: LiveMapTileRetries?,
    details: MapDetailLoading? = null,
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
            provider = remember(basemapProvider, retries) { basemapProvider.askedAgainBy(retries) }
        )
        val extrasSource = rememberCustomVectorTileSource(
            options = CustomVectorTileSourceOptions {
                minZoom = OPENHIKES_EXTRAS_MIN_ZOOM
                maxZoom = sourceSpec.extrasMaxZoom
            },
            provider = rememberDetailTileProvider(extrasProvider, details, retries)
        )
        val labelSource = rememberOpenHikesLabelSource(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            sourceSpec = sourceSpec,
            labelSpec = labelSpec,
            labelTileProviderFactory = labelTileProviderFactory,
            details = details,
            retries = retries
        )
        val pathSource = rememberOpenHikesPathSource(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            sourceSpec = sourceSpec,
            pathTileProviderFactory = pathTileProviderFactory,
            details = details,
            retries = retries
        )
        val waterSource = rememberOpenHikesWaterSource(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            sourceSpec = sourceSpec,
            waterTileProviderFactory = waterTileProviderFactory,
            retries = retries
        )
        for (slot in OpenHikesVectorLayerSlot.entries) {
            when (slot) {
                OpenHikesVectorLayerSlot.BACKGROUND -> BackgroundLayer(
                    id = "openhikes-bg-empty",
                    color = const(palette.empty)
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
                    waterSource = waterSource,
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
                OpenHikesVectorLayerSlot.BUILT -> OpenHikesBuiltLayers(basemapSource, extrasSource, palette)
                OpenHikesVectorLayerSlot.PATHS -> {
                    OpenHikesTreeLayers(source = extrasSource, palette = palette)
                    OpenHikesPathLayers(source = pathSource, palette = palette)
                    OpenHikesBasemapRoadLayers(source = basemapSource, palette = palette, onBridges = true)
                }
                OpenHikesVectorLayerSlot.EARLY_ICONS,
                OpenHikesVectorLayerSlot.DETAILS,
                OpenHikesVectorLayerSlot.DETAIL_ICONS -> OpenHikesPointSlotLayers(
                    slot = slot,
                    source = labelSource,
                    palette = palette
                )
                OpenHikesVectorLayerSlot.ADDRESSES -> OpenHikesAddressLabelLayers(
                    source = labelSource,
                    palette = palette
                )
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
                    HikingRoutesLayers(provider = it, lines = hikingRoutesLines, details = details, retries = retries)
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
    waterTileProviderFactory: OpenHikesWaterTileProviderFactory,
    retries: LiveMapTileRetries?
): CustomVectorTileSource {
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
        provider = remember(waterProvider, retries) { waterProvider.askedAgainBy(retries) }
    )
    ExtrasTileRetryEffect(waterSource, waterProvider.extrasRetries, retries, maxZoom = sourceSpec.basemapMaxZoom)
    return waterSource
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
    OpenHikesLanduseFillLayer(basemapSource = basemapSource, palette = palette)
    FillLayer(
        id = "openhikes-extras-parks",
        source = extrasSource,
        sourceLayer = "parks",
        color = const(palette.parks),
        opacity = const(PARKS_OPACITY)
    )
    OpenHikesGroundPatternLayers(basemapSource = basemapSource, palette = palette)
}

@Composable
@MaplibreComposable
private fun OpenHikesLanduseFillLayer(basemapSource: VectorSource, palette: OpenHikesVectorPalette) {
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
            case(label = OpenHikesGroundKinds.FOREST_KINDS, output = const(palette.forest)),
            case(label = OpenHikesGroundKinds.MEADOW_KINDS, output = const(palette.meadow)),
            case(label = OpenHikesGroundKinds.SCRUB_KINDS, output = const(palette.scrub)),
            case(label = OpenHikesGroundKinds.HEATH_KINDS, output = const(palette.heath)),
            case(label = OpenHikesGroundKinds.FARMLAND_KINDS, output = const(palette.farmland)),
            case(label = OpenHikesGroundKinds.FARMYARD_KINDS, output = const(palette.farmyard)),
            case(label = OpenHikesGroundKinds.ORCHARD_KINDS, output = const(palette.orchard)),
            case(label = OpenHikesGroundKinds.RESIDENTIAL_KINDS, output = const(palette.residential)),
            case(label = OpenHikesGroundKinds.COMMERCIAL_KINDS, output = const(palette.commercial)),
            case(label = OpenHikesGroundKinds.RETAIL_KINDS, output = const(palette.retail)),
            case(label = OpenHikesGroundKinds.INDUSTRIAL_KINDS, output = const(palette.industrial)),
            case(label = OpenHikesGroundKinds.CEMETERY_KINDS, output = const(palette.cemetery)),
            case(label = OpenHikesGroundKinds.CAMPUS_KINDS, output = const(palette.campus)),
            case(label = OpenHikesGroundKinds.PITCH_KINDS, output = const(palette.pitch)),
            case(label = OpenHikesGroundKinds.RECREATION_KINDS, output = const(palette.recreation)),
            case(label = OpenHikesGroundKinds.CAMP_KINDS, output = const(palette.campArea)),
            case(label = OpenHikesGroundKinds.PEDESTRIAN_KINDS, output = const(palette.pedestrianRoad)),
            case(label = OpenHikesGroundKinds.PARKING_KINDS, output = const(palette.parkingArea)),
            case(label = OpenHikesGroundKinds.BEACH_KINDS, output = const(palette.beach)),
            case(label = OpenHikesGroundKinds.ROCK_KINDS, output = const(palette.bareRock)),
            case(label = OpenHikesGroundKinds.GLACIER_KINDS, output = const(palette.glacier)),
            case(label = OpenHikesGroundKinds.WETLAND_KINDS, output = const(palette.wetland)),
            case(label = OpenHikesGroundKinds.QUARRY_KINDS, output = const(palette.quarry)),
            fallback = const(palette.landuse)
        ),
        opacity = const(LANDUSE_OPACITY)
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
internal fun OpenHikesReliefContourLabelsLayer(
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
internal fun OpenHikesBuiltLayers(
    basemapSource: VectorSource,
    extrasSource: VectorSource,
    palette: OpenHikesVectorPalette
) {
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
    val buildingFilter = switch(
        input = feature["kind"],
        case(label = OpenHikesGroundKinds.EXCLUDED_BUILDING_KINDS, output = const(false)),
        fallback = const(true)
    )
    FillLayer(
        id = "openhikes-buildings",
        source = basemapSource,
        sourceLayer = "buildings",
        minZoom = BUILDINGS_MIN_ZOOM,
        filter = buildingFilter,
        color = const(palette.buildings),
        opacity = const(BUILDINGS_OPACITY)
    )
    LineLayer(
        id = "openhikes-buildings-outline",
        source = basemapSource,
        sourceLayer = "buildings",
        minZoom = BUILDINGS_OUTLINE_MIN_ZOOM,
        filter = buildingFilter,
        color = const(palette.buildingOutline),
        width = const(BUILDINGS_OUTLINE_WIDTH_DP.dp),
        join = const(LineJoin.Round)
    )
    OpenHikesBasemapRoadLayers(source = basemapSource, palette = palette, onBridges = false)
    // At Chamonix the lifts are in the extras' roads, while the paths below them are in both
    // archives. Only the lift layers should read roads from the second source.
    OpenHikesAerialwayLayers(source = extrasSource, palette = palette, idPrefix = "openhikes-extras-aerialway")
    LineLayer(
        id = "openhikes-boundaries",
        source = basemapSource,
        sourceLayer = "boundaries",
        color = const(palette.boundaries),
        width = const(BOUNDARY_WIDTH_DP.dp),
        dasharray = const(listOf<Number>(BOUNDARY_DASH, BOUNDARY_GAP))
    )
}

@Composable
@MaplibreComposable
internal fun OpenHikesPoiLayers(source: VectorSource, idPrefix: String, palette: OpenHikesVectorPalette) {
    // Both archives use the same named SDF sprites. Repeated off-screen captures with
    // asynchronously registered painters could put the toilets symbol on a water point.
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
            case(label = OpenHikesPoiStyle.TOILET_KINDS, output = image("openhikes-toilets")),
            case(label = OpenHikesPoiStyle.SHELTER_KINDS, output = image("openhikes-shelter")),
            case(label = OpenHikesPoiStyle.VIEWPOINT_KINDS, output = image("openhikes-viewpoint")),
            case(label = OpenHikesPoiStyle.CAMP_KINDS, output = image("openhikes-camp")),
            case(label = OpenHikesPoiStyle.HOSPITAL_KINDS, output = image("openhikes-hospital")),
            case(
                label = OpenHikesPoiStyle.TRANSIT_STATION_KINDS,
                output = switch(
                    input = feature["kind_detail"],
                    case(label = "aerialway", output = image("openhikes-lift")),
                    fallback = image("openhikes-train")
                )
            ),
            fallback = image("openhikes-water")
        ),
        iconColor = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.WATER_KINDS, output = const(palette.poiWater)),
            case(label = OpenHikesPoiStyle.TOILET_KINDS, output = const(palette.poiToilets)),
            case(label = OpenHikesPoiStyle.SHELTER_KINDS, output = const(palette.poiShelter)),
            case(label = OpenHikesPoiStyle.VIEWPOINT_KINDS, output = const(palette.poiViewpoint)),
            case(label = OpenHikesPoiStyle.CAMP_KINDS, output = const(palette.poiCamp)),
            case(label = OpenHikesPoiStyle.HOSPITAL_KINDS, output = const(palette.poiMedical)),
            case(label = OpenHikesPoiStyle.TRANSIT_STATION_KINDS, output = const(palette.poiTransit)),
            fallback = const(palette.poiWater)
        ),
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
            case(label = OpenHikesPoiStyle.SADDLE_KINDS, output = image("openhikes-saddle")),
            fallback = image("openhikes-peak")
        ),
        iconColor = const(palette.labelLandmark),
        iconHaloColor = const(palette.poiHalo),
        iconHaloWidth = const(POI_HALO_WIDTH_DP.dp),
        // The mark belongs to the name written under it, placed first in a higher slot: it is
        // drawn wherever that name is, rather than lost to it.
        iconAllowOverlap = const(true)
    )
}
