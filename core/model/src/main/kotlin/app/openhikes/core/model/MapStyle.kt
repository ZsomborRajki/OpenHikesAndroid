package app.openhikes.core.model

/**
 * Optional local-build developer API key slot for third-party commercial tile providers.
 */
enum class MapApiKeySlot {
    STADIA,
    THUNDERFOREST
}

/**
 * Provider credentials the build carries: `secrets.properties` / `local.properties` for a local
 * build, and for a release build also Gradle properties or environment variables, which is how a
 * Google Play build gets them. A build without them still draws every free style.
 */
data class MapProviderKeys(val stadiaApiKey: String? = null, val thunderforestApiKey: String? = null) {
    fun keyFor(slot: MapApiKeySlot?): String? = when (slot) {
        null -> null
        MapApiKeySlot.STADIA -> stadiaApiKey?.trim()?.takeIf { it.isNotEmpty() }
        MapApiKeySlot.THUNDERFOREST -> thunderforestApiKey?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun isUsable(style: MapStyle): Boolean = style.apiKeySlot == null || keyFor(style.apiKeySlot) != null

    fun hasMissingKeys(styles: List<MapStyle> = MapStyleCatalog.all): Boolean = styles.any { !isUsable(it) }

    companion object {
        val Empty = MapProviderKeys()
    }
}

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
    DARK;

    val shadingLook: ReliefShading.Look
        get() = when (this) {
            LIGHT -> ReliefShading.Look.LIGHT
            DARK -> ReliefShading.Look.DARK
        }

    val contoursLook: ReliefContours.Look
        get() = when (this) {
            LIGHT -> ReliefContours.Look.LIGHT
            DARK -> ReliefContours.Look.DARK
        }
}

/**
 * Selectable base map definition shown in Map Modes and resolved by `:core:map`.
 *
 * Provider terms such as [supportsBulkDownload] and [attribution] live directly on catalog entries
 * so downstream code projects licensing invariants rather than duplicating them. [requiresPro]
 * marks the styles OpenHikes Pro unlocks: what [ProEntitlement] gates, and what the paywall lists.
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
    val supportsBulkDownload: Boolean,
    val apiKeySlot: MapApiKeySlot?,
    val chrome: MapChrome = MapChrome.LIGHT,
    val vectorPalette: OpenHikesVectorPaletteId? = null,
    val reliefStyle: MapReliefStyle? = null,
    val requiresPro: Boolean = false,
    val keepsBrowsedTiles: Boolean = false
) {
    val requiresApiKey: Boolean
        get() = apiKeySlot != null

    /**
     * Resolves [urlTemplate] with `{key}` substituted from [keys], or `null` if unavailable.
     */
    fun resolvedUrl(keys: MapProviderKeys = MapProviderKeys.Empty): String? {
        val template = urlTemplate
        val slot = apiKeySlot
        return when {
            template == null -> null
            slot == null -> template
            else -> keys.keyFor(slot)?.let { key -> template.replace(KEY_PLACEHOLDER, key) }
        }
    }

    fun isUsable(keys: MapProviderKeys = MapProviderKeys.Empty): Boolean = keys.isUsable(this)

    private companion object {
        const val KEY_PLACEHOLDER = "{key}"
    }
}

/**
 * Canonical catalog of selectable Android map styles in display order.
 *
 * Mirrors iOS OpenHikes's `TileProvider` catalog while adapting native map styles to MapLibre
 * Compose on Android: free OpenHikes vector (offline-capable default), free OpenFreeMap vector,
 * classic OpenStreetMap raster, plus the OpenHikes Pro styles: OpenHikes Dark, OpenHikes Terrain
 * Dark, and the commercial outdoor providers, which also need their key in the build.
 *
 * Adding a Pro style is one entry here with `requiresPro = true` (and its key slot, if it has one),
 * its [MapStyleId], a name and a Map Modes summary, its attribution, and a swatch: the gate, the
 * locked card and the paywall's list all follow from the entry.
 */
object MapStyleCatalog {
    private const val OPENHIKES_MAX_ZOOM = 15
    private const val OPENFREEMAP_MAX_ZOOM = 18
    private const val OSM_MAX_ZOOM = 19
    private const val STADIA_MAX_ZOOM = 20
    private const val THUNDERFOREST_MAX_ZOOM = 22

    const val OPENFREEMAP_LIBERTY_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val OSM_RASTER_URL_TEMPLATE = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    const val STADIA_OUTDOORS_URL_TEMPLATE =
        "https://tiles.stadiamaps.com/tiles/outdoors/{z}/{x}/{y}.png?api_key={key}"
    const val STAMEN_TERRAIN_URL_TEMPLATE =
        "https://tiles.stadiamaps.com/tiles/stamen_terrain/{z}/{x}/{y}.png?api_key={key}"
    const val THUNDERFOREST_OUTDOORS_URL_TEMPLATE =
        "https://tile.thunderforest.com/outdoors/{z}/{x}/{y}.png?apikey={key}"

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
        supportsBulkDownload = false,
        apiKeySlot = null,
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
        supportsBulkDownload = false,
        apiKeySlot = null,
        chrome = MapChrome.DARK,
        vectorPalette = OpenHikesVectorPaletteId.DARK,
        reliefStyle = null,
        requiresPro = true,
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
        supportsBulkDownload = false,
        apiKeySlot = null,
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
        supportsBulkDownload = false,
        apiKeySlot = null,
        chrome = MapChrome.DARK,
        vectorPalette = OpenHikesVectorPaletteId.DARK,
        reliefStyle = MapReliefStyle.DARK,
        requiresPro = true,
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
        supportsOfflineCountries = false,
        supportsBulkDownload = false,
        apiKeySlot = null
    )

    /**
     * Never keeps browsed tiles. The OSMF Tile Usage Policy (operations.osmfoundation.org/policies/
     * tiles) lists "bulk downloading ("scraping") and offline use" as prohibited: "Offline use is
     * not permitted on tile.openstreetmap.org." Only re-visits from the ordinary cache, honoring
     * its caching headers, are allowed. MapLibre's ambient cache does not read its
     * `stale-if-error`, so offline it can draw an older tile than that allows (see
     * `useAmbientCache` in `:core:map`, and issue #376).
     */
    val openStreetMapRaster = MapStyle(
        id = MapStyleId.OSM_RASTER,
        kind = MapStyleKind.RASTER_TILES,
        urlTemplate = OSM_RASTER_URL_TEMPLATE,
        maximumZoom = OSM_MAX_ZOOM,
        attribution = MapAttribution.forOpenStreetMapRaster(showsHikingRoutes = false),
        supportsOfflineCountries = false,
        supportsBulkDownload = false,
        apiKeySlot = null
    )

    /**
     * Keeps browsed tiles, up to [KeptTileQuota.STADIA] on the device. Stadia Maps' Terms of Service
     * (effective November 9, 2026, stadiamaps.com/terms-of-service), section 8, item 4, forbid bulk
     * downloading "except for the purpose of caching small amounts of data for offline use in a
     * mobile application", "not to exceed 100MB cached at a time per device". Their offline guide
     * (docs.stadiamaps.com/tutorials/offline-maps-with-flutter-maplibre-gl, read December 19, 2026)
     * asks that such a cache "observe the HTTP cache headers" and "attempt revalidate expired cache
     * entries whenever possible, but may serve a stale tile if the user's device is offline": a kept
     * tile answers only when the network cannot, so online the network always answers first, and
     * offline it is drawn however old. The guide also asks for "an active subscription to Stadia
     * Maps covering the tiles you are caching", which is the key's, not the hiker's.
     */
    val stadiaOutdoors = MapStyle(
        id = MapStyleId.STADIA_OUTDOORS,
        kind = MapStyleKind.RASTER_TILES,
        urlTemplate = STADIA_OUTDOORS_URL_TEMPLATE,
        maximumZoom = STADIA_MAX_ZOOM,
        attribution = MapAttribution.forStadiaOutdoors(showsHikingRoutes = false),
        supportsOfflineCountries = false,
        supportsBulkDownload = true,
        apiKeySlot = MapApiKeySlot.STADIA,
        requiresPro = true,
        keepsBrowsedTiles = true
    )

    /** Keeps browsed tiles under the same Stadia Maps terms and device quota as [stadiaOutdoors]. */
    val stamenTerrain = MapStyle(
        id = MapStyleId.STAMEN_TERRAIN,
        kind = MapStyleKind.RASTER_TILES,
        urlTemplate = STAMEN_TERRAIN_URL_TEMPLATE,
        maximumZoom = STADIA_MAX_ZOOM,
        attribution = MapAttribution.forStamenTerrain(showsHikingRoutes = false),
        supportsOfflineCountries = false,
        supportsBulkDownload = true,
        apiKeySlot = MapApiKeySlot.STADIA,
        requiresPro = true,
        keepsBrowsedTiles = true
    )

    /**
     * Keeps browsed tiles, with no size or age limit of its own. Thunderforest's terms
     * (thunderforest.com/terms, read December 19, 2026) say "Tiles may be cached in-browser and
     * on-device for offline use" and "Apps may retain tiles beyond the HTTP Expiry date, until fresh
     * tiles are downloaded", while "Absolutely no bulk-downloading scraping, pre-downloading,
     * pre-caching or anything similar" is allowed without a plan for it. Only tiles the map drew are
     * kept, so nothing is fetched ahead, and a fresh copy replaces the kept one
     * ([KeptTileSource.keptOnlyUntilFresh]).
     */
    val thunderforestOutdoors = MapStyle(
        id = MapStyleId.THUNDERFOREST_OUTDOORS,
        kind = MapStyleKind.RASTER_TILES,
        urlTemplate = THUNDERFOREST_OUTDOORS_URL_TEMPLATE,
        maximumZoom = THUNDERFOREST_MAX_ZOOM,
        attribution = MapAttribution.forThunderforestOutdoors(showsHikingRoutes = false),
        supportsOfflineCountries = false,
        supportsBulkDownload = false,
        apiKeySlot = MapApiKeySlot.THUNDERFOREST,
        requiresPro = true,
        keepsBrowsedTiles = true
    )

    val all: List<MapStyle> = listOf(
        openHikes,
        openHikesDark,
        openHikesTerrain,
        openHikesTerrainDark,
        openFreeMap,
        openStreetMapRaster,
        stadiaOutdoors,
        stamenTerrain,
        thunderforestOutdoors
    )

    val default: MapStyle = openHikes

    /**
     * Looks up a style by [id], falling back to [default] when blank or unrecognized.
     */
    fun style(id: String?): MapStyle = all.firstOrNull { it.id == id } ?: default

    /**
     * Resolves the style the map can actually render for a persisted [id] given [keys] and the
     * hiker's [entitlement]: every place a style is drawn or acted on goes through here.
     *
     * A style whose key is missing, or a Pro style the entitlement does not allow, falls back to
     * [default] without overwriting the stored preference: the map never renders blank 401 tiles or
     * tiles nobody pays for, and a Pro style comes back by itself once Pro does.
     */
    fun renderable(id: String?, keys: MapProviderKeys, entitlement: ProEntitlement): MapStyle {
        val stored = style(id)
        return if (stored.isUsable(keys) && entitlement.allows(stored)) stored else default
    }

    fun usableStyles(keys: MapProviderKeys = MapProviderKeys.Empty): List<MapStyle> = all.filter { it.isUsable(keys) }

    /**
     * The Pro styles this build can draw, in catalog order: exactly what OpenHikes Pro unlocks here,
     * so exactly what the paywall lists. A style whose key is not in the build is left out, because
     * it cannot be drawn, so it is never sold.
     */
    fun proStyles(keys: MapProviderKeys): List<MapStyle> = all.filter { it.requiresPro && it.isUsable(keys) }
}
