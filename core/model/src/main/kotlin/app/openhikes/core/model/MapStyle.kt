package app.openhikes.core.model

/**
 * Rendering pipeline category backing a selectable [MapStyle].
 */
enum class MapStyleKind {
    /** OpenHikes PMTiles vector basemap + hiking extras with offline country archive support. */
    OPENHIKES_VECTOR,

    /** Remote MapLibre JSON vector style URL (such as OpenFreeMap Liberty). */
    REMOTE_VECTOR_STYLE,

    /** Standard Slippy XYZ raster tile source rendered beneath hiking overlays and routes. */
    RASTER_TILES
}

/**
 * Appearance polarity of controls drawn over a map surface, following the rendered map rather
 * than the device's system appearance so floating controls remain high-contrast over both dark
 * and light cartography at every hour.
 */
enum class MapChrome {
    LIGHT,
    DARK,
    SYSTEM;

    fun resolveDarkTheme(systemDarkTheme: Boolean): Boolean = when (this) {
        LIGHT -> false
        DARK -> true
        SYSTEM -> systemDarkTheme
    }
}

/** MapLibre uses 512 dp per tile. The same ground scale on Carto’s 256 px tiles is one zoom deeper. */
const val CARTO_ZOOM_OFFSET = 1

/**
 * Vector color palette selected for an OpenHikes vector style.
 */
enum class OpenHikesVectorPaletteId {
    /** Classic light OpenHikes cartography. */
    CARTO_LIGHT,

    /** Night-tuned dark OpenHikes cartography (shared by OpenHikes Dark & Terrain Dark). */
    DARK,

    /** Light pale-ground cartography tuned so shaded relief and contours read cleanly. */
    TERRAIN_LIGHT
}

/**
 * On-device Copernicus DEM shaded relief & contour styling for an OpenHikes vector map.
 */
enum class MapReliefStyle {
    LIGHT,
    DARK
}

/**
 * Selectable base map definition shown in Map Modes and resolved by `:core:map`.
 *
 * Provider terms such as [attribution] and [keepsBrowsedTiles] live directly on catalog entries
 * so downstream code projects licensing invariants rather than duplicating them.
 *
 * [keepsBrowsedTiles] says whether *Auto-Save Tiles* may keep the tiles this style draws near a
 * selected hike for offline use (see [KeptTileRules]). It is true only where the provider's
 * published terms allow keeping viewed tiles offline; terms that forbid it or say nothing leave it
 * false. Each catalog entry cites the terms read.
 */
data class MapStyle(
    val id: String,
    val kind: MapStyleKind,
    val urlTemplate: String?,
    val maximumZoom: Int,
    val attribution: MapAttribution,
    val supportsOfflineCountries: Boolean,
    val chrome: MapChrome = MapChrome.LIGHT,
    val vectorPalette: OpenHikesVectorPaletteId? = null,
    val reliefStyle: MapReliefStyle? = null,
    val keepsBrowsedTiles: Boolean = false
)

/**
 * Canonical catalog of selectable Android map styles in display order.
 *
 * Mirrors iOS OpenHikes's `TileProvider` catalog while adapting native map styles to MapLibre
 * Compose on Android: the OpenHikes vector maps (offline-capable, the light one the default) in four
 * palettes, OpenFreeMap vector, and classic OpenStreetMap raster.
 */
object MapStyleCatalog {
    private const val OPENHIKES_MAX_ZOOM = 15
    private const val OPENFREEMAP_MAX_ZOOM = 18
    private const val OSM_MAX_ZOOM = 19

    const val OPENFREEMAP_LIBERTY_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val OSM_RASTER_URL_TEMPLATE = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"

    /**
     * Keeps browsed tiles: the OpenHikes tile server is the project's own and serves whole countries
     * for offline use. Its data is OpenStreetMap's, which "You are free to copy, distribute,
     * transmit and adapt ... as long as you credit OpenStreetMap and its contributors"
     * (openstreetmap.org/copyright), and ESA WorldCover's land cover, "provided free of charge,
     * without restriction of use" under CC BY 4.0 (esa-worldcover.org/en/data-access). Both credits
     * stay on the map offline. Tiles a downloaded country already holds are never kept.
     */
    val openHikes = MapStyle(
        id = MapStyleId.OPENHIKES,
        kind = MapStyleKind.OPENHIKES_VECTOR,
        urlTemplate = null,
        maximumZoom = OPENHIKES_MAX_ZOOM,
        attribution = MapAttribution.forOpenHikes(showsHikingRoutes = false),
        supportsOfflineCountries = true,
        chrome = MapChrome.LIGHT,
        vectorPalette = OpenHikesVectorPaletteId.CARTO_LIGHT,
        reliefStyle = null,
        keepsBrowsedTiles = true
    )

    /** Keeps browsed tiles, as [openHikes]: the same tiles in another palette. */
    val openHikesDark = MapStyle(
        id = MapStyleId.OPENHIKES_DARK,
        kind = MapStyleKind.OPENHIKES_VECTOR,
        urlTemplate = null,
        maximumZoom = OPENHIKES_MAX_ZOOM,
        attribution = MapAttribution.forOpenHikes(showsHikingRoutes = false),
        supportsOfflineCountries = true,
        chrome = MapChrome.DARK,
        vectorPalette = OpenHikesVectorPaletteId.DARK,
        reliefStyle = null,
        keepsBrowsedTiles = true
    )

    /** Keeps browsed tiles, as [openHikes]: the same tiles in another palette. */
    val openHikesTerrain = MapStyle(
        id = MapStyleId.OPENHIKES_TERRAIN,
        kind = MapStyleKind.OPENHIKES_VECTOR,
        urlTemplate = null,
        maximumZoom = OPENHIKES_MAX_ZOOM,
        attribution = MapAttribution.forOpenHikesTerrain(showsHikingRoutes = false),
        supportsOfflineCountries = true,
        chrome = MapChrome.LIGHT,
        vectorPalette = OpenHikesVectorPaletteId.TERRAIN_LIGHT,
        reliefStyle = MapReliefStyle.LIGHT,
        keepsBrowsedTiles = true
    )

    /** Keeps browsed tiles, as [openHikes]: the same tiles in another palette. */
    val openHikesTerrainDark = MapStyle(
        id = MapStyleId.OPENHIKES_TERRAIN_DARK,
        kind = MapStyleKind.OPENHIKES_VECTOR,
        urlTemplate = null,
        maximumZoom = OPENHIKES_MAX_ZOOM,
        attribution = MapAttribution.forOpenHikesTerrain(showsHikingRoutes = false),
        supportsOfflineCountries = true,
        chrome = MapChrome.DARK,
        vectorPalette = OpenHikesVectorPaletteId.DARK,
        reliefStyle = MapReliefStyle.DARK,
        keepsBrowsedTiles = true
    )

    /**
     * Never keeps browsed tiles. OpenFreeMap's Terms of Service (last updated December 17, 2026,
     * openfreemap.org/tos) forbid automated collection "except for offline downloads as described
     * below", which are deliberate downloads "each started by the user", of at most 3,000 tiles and
     * 50 MB. They say nothing about keeping tiles a map viewed, so they are not kept.
     */
    val openFreeMap = MapStyle(
        id = MapStyleId.OPENFREEMAP,
        kind = MapStyleKind.REMOTE_VECTOR_STYLE,
        urlTemplate = OPENFREEMAP_LIBERTY_STYLE_URL,
        maximumZoom = OPENFREEMAP_MAX_ZOOM,
        attribution = MapAttribution.forOpenFreeMap(showsHikingRoutes = false),
        supportsOfflineCountries = false
    )

    /**
     * Never keeps browsed tiles. The OSMF Tile Usage Policy (operations.osmfoundation.org/policies/
     * tiles) lists "bulk downloading ("scraping") and offline use" as prohibited: "Offline use is
     * not permitted on tile.openstreetmap.org." Only re-visits from the ordinary cache, honoring
     * its caching headers, are allowed. See the MapLibre ambient cache section of
     * docs/architecture.md for the expiry rule.
     */
    val openStreetMapRaster = MapStyle(
        id = MapStyleId.OSM_RASTER,
        kind = MapStyleKind.RASTER_TILES,
        urlTemplate = OSM_RASTER_URL_TEMPLATE,
        maximumZoom = OSM_MAX_ZOOM,
        attribution = MapAttribution.forOpenStreetMapRaster(showsHikingRoutes = false),
        supportsOfflineCountries = false
    )

    val all: List<MapStyle> = listOf(
        openHikes,
        openHikesDark,
        openHikesTerrain,
        openHikesTerrainDark,
        openFreeMap,
        openStreetMapRaster
    )

    val default: MapStyle = openHikes

    /** The same map drawn light and dark: what a change of the phone's theme switches between. */
    private val lightAndDark: List<Pair<MapStyle, MapStyle>> = listOf(
        openHikes to openHikesDark,
        openHikesTerrain to openHikesTerrainDark
    )

    /** The map of a hiker who picked none, on a phone whose dark mode is [darkMode]. */
    fun defaultFor(darkMode: Boolean): MapStyle = counterpartFor(default, darkMode)

    /** [style] as it is drawn for [darkMode], or [style] itself when it is drawn one way only. */
    fun counterpartFor(style: MapStyle, darkMode: Boolean): MapStyle {
        val (light, dark) = lightAndDark.firstOrNull { style == it.first || style == it.second } ?: return style
        return if (darkMode) dark else light
    }

    /**
     * Looks up a style by [id], falling back to [default] when blank or unrecognized.
     */
    fun style(id: String?): MapStyle = all.firstOrNull { it.id == id } ?: default
}
