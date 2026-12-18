package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.ui.theme.OpenHikesMapLand

/**
 * Full cartographic color palette for OpenHikes's native MapLibre Compose vector styles.
 *
 * Mirrors iOS `VectorTilePalette.carto`, `VectorTileTerrainPalette`, and `VectorTileDarkPalette`
 * so OpenHikes, OpenHikes Dark, OpenHikes Terrain, and OpenHikes Terrain Dark each render with
 * deterministic colors independent of the device's system dark mode.
 */
internal data class OpenHikesVectorPalette(
    val water: Color,
    val waterGlow: Color,
    val waterTunnelFill: Color,
    val bridgeArea: Color,
    val earth: Color,
    val forest: Color,
    val meadow: Color,
    val scrub: Color,
    val bareRock: Color,
    val glacier: Color,
    val farmland: Color,
    val landuse: Color,
    val residential: Color,
    val parks: Color,
    val protectedAreaEdge: Color,
    val aboriginalLandsEdge: Color,
    val buildings: Color,
    val roadCasing: Color,
    val roadSurface: Color,
    val motorway: Color,
    val trunkRoad: Color,
    val primaryRoad: Color,
    val secondaryRoad: Color,
    val boundaries: Color,
    val footpath: Color,
    val track: Color,
    val cycleway: Color,
    val bridleway: Color,
    val footpathClosed: Color,
    val trackClosed: Color,
    val cyclewayClosed: Color,
    val bridlewayClosed: Color,
    val pathBand: Color,
    val pathBandOpacity: Float,
    val pathBridgeCasing: Color,
    val pathTunnelCasing: Color,
    /** A cliff's line and teeth, and the plain line of a cliff whose falling side is unknown. */
    val cliff: Color,
    val embankment: Color,

    /** A ridge's or an arête's dots: quieter than a cliff, so they never read as a trail. */
    val ridge: Color,
    val contourLine: Color,
    val contourPlainAlpha: Float,
    val contourIndexAlpha: Float,
    val poiHalo: Color,
    val poiWater: Color,
    val poiToilets: Color,
    val poiBench: Color,
    val poiShelter: Color,
    val poiViewpoint: Color,
    val poiParking: Color,
    val labelPlace: Color,
    val labelMinorPlace: Color,
    val labelWater: Color,
    val labelLandmark: Color,
    val labelHut: Color,
    val labelHalo: Color,
    val labelRoad: Color,
    val labelPath: Color,
    val roadNumberFill: Color,
    val roadNumberEdge: Color,
    val roadNumberInk: Color,
    val onewayTraffic: Color,
    val onewayWalkers: Color,
    val labelProtectedArea: Color,
    val labelAboriginalLands: Color
)

/**
 * Classic light OpenHikes cartography inspired by OpenStreetMap Carto.
 */
internal val OpenHikesCartoLightPalette = OpenHikesVectorPalette(
    water = Color(0xFFAAD3DF),
    waterGlow = Color(0xFFFFFFFF),
    waterTunnelFill = Color(0xFFF3F7F7),
    bridgeArea = Color(0xFFB8B8B8),
    earth = OpenHikesMapLand.Light,
    forest = Color(0xFFADD19E),
    meadow = Color(0xFFCDEBB0),
    scrub = Color(0xFFC8D7AB),
    bareRock = Color(0xFFEEE5DC),
    glacier = Color(0xFFDDECEC),
    farmland = Color(0xFFEEF0D5),
    landuse = Color(0xFFE7E2D3),
    residential = Color(0xFFE0DFDF),
    parks = Color(0xFFC8FACC),
    protectedAreaEdge = Color(0xFF008000),
    aboriginalLandsEdge = Color(0xFF82643A),
    buildings = Color(0xFFD9D0C9),
    roadCasing = Color(0xFFBBBBBB),
    roadSurface = Color(0xFFFFFFFF),
    motorway = Color(0xFFE892A2),
    trunkRoad = Color(0xFFF9B29C),
    primaryRoad = Color(0xFFFCD6A4),
    secondaryRoad = Color(0xFFF7FABF),
    boundaries = Color(0xFF8D618B),
    footpath = Color(0xFFD96B5C),
    track = Color(0xFF996600),
    cycleway = Color(0xFF3355CC),
    bridleway = Color(0xFF008000),
    footpathClosed = Color(0xFFB8A29D),
    trackClosed = Color(0xFFC2A98F),
    cyclewayClosed = Color(0xFF9A9FD6),
    bridlewayClosed = Color(0xFF8FBF8F),
    pathBand = Color(0xFFFFFFFF),
    pathBandOpacity = 0.45f,
    pathBridgeCasing = Color(0xFF4A4A4A),
    pathTunnelCasing = Color(0xFF8A8A8A),
    cliff = Color(0xFF8A8A8A),
    embankment = Color(0xFF7B7B7B),
    ridge = Color(0xFF9E9E9E),
    contourLine = Color(0xFF8C6A4A),
    contourPlainAlpha = ReliefContours.Look.LIGHT.plainAlpha,
    contourIndexAlpha = ReliefContours.Look.LIGHT.indexAlpha,
    poiHalo = Color(0xF0FFFFFF),
    poiWater = Color(0xFF0565BF),
    poiToilets = Color(0xFF5D4B7A),
    poiBench = Color(0xFF734A08),
    poiShelter = Color(0xFF8C4A27),
    poiViewpoint = Color(0xFF0C8416),
    poiParking = Color(0xFF0092DA),
    labelPlace = Color(0xFF222222),
    labelMinorPlace = Color(0xFF4F4F4F),
    labelWater = Color(0xFF2F6699),
    labelLandmark = Color(0xFF6E441E),
    labelHut = Color(0xFF0057C2),
    labelHalo = Color(0xF2FFFFFF),
    labelRoad = Color(0xFF333333),
    labelPath = Color(0xFF5C4033),
    roadNumberFill = Color(0xFFFFFFFF),
    roadNumberEdge = Color(0xFF8F8F8F),
    roadNumberInk = Color(0xFF3B3B3B),
    onewayTraffic = Color(0xFF6E6E6E),
    onewayWalkers = Color(0xFFB31806),
    labelProtectedArea = Color(0xFF006B00),
    labelAboriginalLands = Color(0xFF6E5430)
)

/**
 * Pale-ground terrain cartography matching iOS `VectorTileTerrainPalette` so hillshading and brown
 * contour lines carry the visual weight while woods remain green in shadow and rock stays bare.
 */
internal val OpenHikesTerrainLightPalette = OpenHikesCartoLightPalette.copy(
    earth = Color(0xFFF4F3EC),
    forest = Color(0xFFCFE4C3),
    meadow = Color(0xFFE3F0D2),
    scrub = Color(0xFFDCE6C8),
    bareRock = Color(0xFFEEE9E3),
    glacier = Color(0xFFE6F1F1),
    farmland = Color(0xFFF1F2E2),
    landuse = Color(0xFFECEBE2),
    residential = Color(0xFFE9E8E6),
    parks = Color(0xFFDBF5DC)
)

/**
 * Night-tuned dark cartography matching iOS `VectorTileDarkPalette` (shared by OpenHikes Dark and
 * OpenHikes Terrain Dark): dark near-neutral ground, water lighter than land so streams remain
 * legible across wooded slopes, cased dark roads, and pale warm-brown contours.
 */
internal val OpenHikesDarkPalette = OpenHikesVectorPalette(
    water = Color(0xFF215275),
    waterGlow = Color(0xFF0F1113),
    waterTunnelFill = Color(0xFF14181B),
    bridgeArea = Color(0xFF55585C),
    earth = OpenHikesMapLand.Dark,
    forest = Color(0xFF1B3423),
    meadow = Color(0xFF2C4328),
    scrub = Color(0xFF2A3823),
    bareRock = Color(0xFF2C2927),
    glacier = Color(0xFF35444A),
    farmland = Color(0xFF24261D),
    landuse = Color(0xFF262A27),
    residential = Color(0xFF27282A),
    parks = Color(0xFF1F3B2C),
    protectedAreaEdge = Color(0xFF42A650),
    aboriginalLandsEdge = Color(0xFFB38D58),
    buildings = Color(0xFF383532),
    roadCasing = Color(0xFF0E0F11),
    roadSurface = Color(0xFF4D5157),
    motorway = Color(0xFF93405A),
    trunkRoad = Color(0xFF9B5338),
    primaryRoad = Color(0xFF86662B),
    secondaryRoad = Color(0xFF70733A),
    boundaries = Color(0xFFB383B1),
    footpath = Color(0xFFF28470),
    track = Color(0xFFC99E4C),
    cycleway = Color(0xFF7089FF),
    bridleway = Color(0xFF5CB85C),
    footpathClosed = Color(0xFF8C7672),
    trackClosed = Color(0xFF8A7656),
    cyclewayClosed = Color(0xFF59639E),
    bridlewayClosed = Color(0xFF4E7A4E),
    pathBand = Color(0xFF0F1113),
    pathBandOpacity = 0.5f,
    pathBridgeCasing = Color(0xFFA7ABB0),
    pathTunnelCasing = Color(0xFF7B7E82),
    cliff = Color(0xFF8A8D91),
    embankment = Color(0xFF9A9DA1),
    ridge = Color(0xFF6F7276),
    contourLine = Color(0xFFB89B7C),
    contourPlainAlpha = ReliefContours.Look.DARK.plainAlpha,
    contourIndexAlpha = ReliefContours.Look.DARK.indexAlpha,
    poiHalo = Color(0xF00F1113),
    poiWater = Color(0xFF6DB0F2),
    poiToilets = Color(0xFFB49AE8),
    poiBench = Color(0xFFD4A76A),
    poiShelter = Color(0xFFE0A46E),
    poiViewpoint = Color(0xFF57C063),
    poiParking = Color(0xFF4DB5F0),
    labelPlace = Color(0xFFEDEBE7),
    labelMinorPlace = Color(0xFFC2BFB9),
    labelWater = Color(0xFF8CC4F2),
    labelLandmark = Color(0xFFE3BE96),
    labelHut = Color(0xFF94BCFF),
    labelHalo = Color(0xF00F1113),
    labelRoad = Color(0xFFD9D6D1),
    labelPath = Color(0xFFEBC8BC),
    roadNumberFill = Color(0xFF2E3135),
    roadNumberEdge = Color(0xFF8A8E94),
    roadNumberInk = Color(0xFFE6E3DE),
    onewayTraffic = Color(0xFFA7ABB0),
    onewayWalkers = Color(0xFFF28470),
    labelProtectedArea = Color(0xFF62BE68),
    labelAboriginalLands = Color(0xFFC59D66)
)

internal fun openHikesVectorPaletteFor(paletteId: OpenHikesVectorPaletteId): OpenHikesVectorPalette = when (paletteId) {
    OpenHikesVectorPaletteId.CARTO_LIGHT -> OpenHikesCartoLightPalette
    OpenHikesVectorPaletteId.DARK -> OpenHikesDarkPalette
    OpenHikesVectorPaletteId.TERRAIN_LIGHT -> OpenHikesTerrainLightPalette
}
