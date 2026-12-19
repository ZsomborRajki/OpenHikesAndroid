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
private const val PRIMARY_POIS_MIN_ZOOM = 14f
private const val AMENITY_POIS_MIN_ZOOM = 15f
private const val MICRO_POIS_MIN_ZOOM = 15f
private const val PARKS_OPACITY = 0.28f
private const val LANDCOVER_OPACITY = 0.85f
private const val LANDUSE_OPACITY = 0.68f
private const val BUILDINGS_OPACITY = 0.82f
private const val BOUNDARY_WIDTH_DP = 1.1f
private const val POI_ICON_SIZE_DP = 16
private const val AMENITY_POI_ICON_SIZE_DP = 14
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
    val PARKING_KINDS: List<String> = listOf("parking", "bicycle_parking")
    val CAMP_KINDS: List<String> = listOf("camp_site", "caravan_site")
    val HOSPITAL_KINDS: List<String> = listOf("hospital", "clinic", "doctors")
    val PHARMACY_KINDS: List<String> = listOf("pharmacy")
    val TRANSIT_STATION_KINDS: List<String> =
        listOf("station", "halt", "tram_stop", "bus_station", "subway_entrance", "ferry_terminal")
    val BUS_STOP_KINDS: List<String> = listOf("bus_stop")
    val HOTEL_KINDS: List<String> = listOf("hotel", "hostel", "guest_house", "motel", "chalet")
    val RESTAURANT_KINDS: List<String> = listOf("restaurant", "pub", "bar", "fast_food", "biergarten")
    val CAFE_KINDS: List<String> = listOf("cafe")

    val PRIMARY_KINDS: List<String> =
        WATER_KINDS + TOILET_KINDS + SHELTER_KINDS + VIEWPOINT_KINDS + PARKING_KINDS +
            CAMP_KINDS + HOSPITAL_KINDS + TRANSIT_STATION_KINDS
    val AMENITY_KINDS: List<String> =
        PHARMACY_KINDS + BUS_STOP_KINDS + HOTEL_KINDS + RESTAURANT_KINDS + CAFE_KINDS
    val SUMMIT_KINDS: List<String> = PEAK_KINDS + SADDLE_KINDS
    val MICRO_KINDS: List<String> = BENCH_KINDS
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
     * House numbers and building names ([OpenHikesAddressLabelLayers]): placed after every other
     * symbol, so they only fill the room left.
     */
    ADDRESSES,

    /**
     * Protected areas' names along the inside of their edges ([OpenHikesProtectedAreaNameLayer]):
     * placed after every other name but house numbers and building names, so they give way to the rest.
     */
    AREA_NAMES,

    /**
     * Names and numbers along roads and paths, main roads' plates, and one-way arrows
     * ([OpenHikesLineLabelLayers]): placed after every slot above them, so they give way to a
     * route's sign, a point's icon and a place's name.
     */
    LINE_LABELS,

    /**
     * The town's everyday points: pharmacies, bus stops, hotels, restaurants and cafés by icon
     * ([OpenHikesAmenityPoiLayers]), and the names of those and of hospitals, camps and car parks
     * ([OpenHikesDetailLabelLayers]). Under the hiking routes, so none takes a route sign's place.
     */
    DETAILS,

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
                OpenHikesVectorLayerSlot.DETAILS -> {
                    OpenHikesAmenityPoiLayers(
                        source = basemapSource,
                        idPrefix = "openhikes-basemap-pois",
                        palette = palette
                    )
                    OpenHikesAmenityPoiLayers(
                        source = extrasSource,
                        idPrefix = "openhikes-extras-pois",
                        palette = palette
                    )
                    OpenHikesDetailLabelLayers(source = labelSource, palette = palette)
                }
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
    LineLayer(
        id = "openhikes-boundaries",
        source = basemapSource,
        sourceLayer = "boundaries",
        color = const(palette.boundaries),
        width = const(BOUNDARY_WIDTH_DP.dp),
        dasharray = const(listOf<Number>(BOUNDARY_DASH, BOUNDARY_GAP))
    )
}

@Suppress("LongMethod")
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
    val campIcon = image(openHikesIconPainter(OpenHikesIcons.PoiCamp), size = primarySize, drawAsSdf = true)
    val hospitalIcon = image(openHikesIconPainter(OpenHikesIcons.PoiHospital), size = primarySize, drawAsSdf = true)
    val trainIcon = image(openHikesIconPainter(OpenHikesIcons.PoiTrain), size = primarySize, drawAsSdf = true)
    val benchIcon = image(openHikesIconPainter(OpenHikesIcons.PoiBench), size = microSize, drawAsSdf = true)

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
            case(label = OpenHikesPoiStyle.CAMP_KINDS, output = campIcon),
            case(label = OpenHikesPoiStyle.HOSPITAL_KINDS, output = hospitalIcon),
            case(label = OpenHikesPoiStyle.TRANSIT_STATION_KINDS, output = trainIcon),
            fallback = waterIcon
        ),
        iconColor = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.WATER_KINDS, output = const(palette.poiWater)),
            case(label = OpenHikesPoiStyle.TOILET_KINDS, output = const(palette.poiToilets)),
            case(label = OpenHikesPoiStyle.SHELTER_KINDS, output = const(palette.poiShelter)),
            case(label = OpenHikesPoiStyle.VIEWPOINT_KINDS, output = const(palette.poiViewpoint)),
            case(label = OpenHikesPoiStyle.PARKING_KINDS, output = const(palette.poiParking)),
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
 * Pharmacies, bus stops, hotels, restaurants and cafés by icon, in [OpenHikesVectorLayerSlot.DETAILS]
 * under the hiking routes, so a town's everyday points never take a route sign's place.
 */
@Composable
@MaplibreComposable
private fun OpenHikesAmenityPoiLayers(source: VectorSource, idPrefix: String, palette: OpenHikesVectorPalette) {
    val amenitySize = DpSize(AMENITY_POI_ICON_SIZE_DP.dp, AMENITY_POI_ICON_SIZE_DP.dp)
    val pharmacyIcon = image(openHikesIconPainter(OpenHikesIcons.PoiPharmacy), size = amenitySize, drawAsSdf = true)
    val busIcon = image(openHikesIconPainter(OpenHikesIcons.PoiBus), size = amenitySize, drawAsSdf = true)
    val hotelIcon = image(openHikesIconPainter(OpenHikesIcons.PoiHotel), size = amenitySize, drawAsSdf = true)
    val restaurantIcon = image(openHikesIconPainter(OpenHikesIcons.PoiRestaurant), size = amenitySize, drawAsSdf = true)
    val cafeIcon = image(openHikesIconPainter(OpenHikesIcons.PoiCafe), size = amenitySize, drawAsSdf = true)
    SymbolLayer(
        id = "$idPrefix-amenities",
        source = source,
        sourceLayer = "pois",
        minZoom = AMENITY_POIS_MIN_ZOOM,
        filter = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.AMENITY_KINDS, output = const(true)),
            fallback = const(false)
        ),
        iconImage = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.PHARMACY_KINDS, output = pharmacyIcon),
            case(label = OpenHikesPoiStyle.BUS_STOP_KINDS, output = busIcon),
            case(label = OpenHikesPoiStyle.HOTEL_KINDS, output = hotelIcon),
            case(label = OpenHikesPoiStyle.RESTAURANT_KINDS, output = restaurantIcon),
            case(label = OpenHikesPoiStyle.CAFE_KINDS, output = cafeIcon),
            fallback = restaurantIcon
        ),
        iconColor = switch(
            input = feature["kind"],
            case(label = OpenHikesPoiStyle.PHARMACY_KINDS, output = const(palette.poiMedical)),
            case(label = OpenHikesPoiStyle.BUS_STOP_KINDS, output = const(palette.poiTransit)),
            case(label = OpenHikesPoiStyle.HOTEL_KINDS, output = const(palette.poiLodging)),
            case(label = OpenHikesPoiStyle.RESTAURANT_KINDS, output = const(palette.poiFood)),
            case(label = OpenHikesPoiStyle.CAFE_KINDS, output = const(palette.poiFood)),
            fallback = const(palette.poiFood)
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
