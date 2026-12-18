package app.openhikes.core.model

/**
 * The fixed numbers of *Auto-Save Tiles*: keeping the map tiles a hiker views near the selected
 * hike, so the map around it still draws with no signal.
 *
 * Nothing is ever fetched for keeping. A tile is kept only when the map already loaded it to draw
 * the screen, it lies within [CORRIDOR_BUFFER_METERS] of the hike's line, and the hike holds fewer
 * than [TILE_CAP_PER_HIKE] tiles. The numbers are the iOS app's.
 */
object KeptTileRules {
    /** How far either side of the hike's line a viewed tile is still kept. */
    const val CORRIDOR_BUFFER_METERS = 1_500.0

    /**
     * The most tiles one hike keeps, across every map. Smaller than a deliberate download because
     * it grows quietly over many sessions of browsing.
     */
    const val TILE_CAP_PER_HIKE = 3_000

    /**
     * Room left free on the disk before another tile is written, so keeping tiles never fills the
     * phone: past it, tiles are simply not kept and the map goes on drawing.
     */
    const val FREE_SPACE_RESERVE_BYTES = 200L * 1_024L * 1_024L
}

/**
 * A ceiling a provider's terms put on the tiles one device may keep, shared by every
 * [KeptTileSource] that names it.
 */
enum class KeptTileQuota(val byteLimit: Long) {
    /**
     * Stadia Maps' Terms of Service (effective November 9, 2026), section 8, item 4, allow "caching
     * small amounts of data for offline use in a mobile application" as long as it does "not exceed
     * 100MB cached at a time per device". Stadia Outdoors and Stamen Terrain share it.
     */
    STADIA(byteLimit = 100L * 1_000L * 1_000L)
}

/** The deepest zoom the OpenHikes map asks for with no connection; it overzooms past it. */
const val OPENHIKES_OFFLINE_MAX_ZOOM = 14
private const val STADIA_MAX_ZOOM = 20
private const val THUNDERFOREST_MAX_ZOOM = 22

/**
 * A map whose browsed tiles can be kept, and the folder they are kept under. Only maps whose
 * provider's terms allow keeping tiles for offline use are here; each [MapStyle.keepsBrowsedTiles]
 * cites the terms read.
 *
 * The OpenHikes maps share two sources, the basemap and its extras, whatever palette draws them.
 * They are kept only up to [maximumKeptZoom], the deepest zoom the OpenHikes map asks for with no
 * connection (it draws deeper zooms from those tiles), so no kept tile is one it would never read.
 */
enum class KeptTileSource(
    val storageName: String,
    val maximumKeptZoom: Int,
    val quota: KeptTileQuota? = null,
    val rasterStyleId: String? = null
) {
    OPENHIKES_BASEMAP(storageName = "openhikes-basemap", maximumKeptZoom = OPENHIKES_OFFLINE_MAX_ZOOM),
    OPENHIKES_EXTRAS(storageName = "openhikes-extras", maximumKeptZoom = OPENHIKES_OFFLINE_MAX_ZOOM),
    STADIA_OUTDOORS(
        storageName = "stadia-outdoors",
        maximumKeptZoom = STADIA_MAX_ZOOM,
        quota = KeptTileQuota.STADIA,
        rasterStyleId = MapStyleId.STADIA_OUTDOORS
    ),
    STAMEN_TERRAIN(
        storageName = "stamen-terrain",
        maximumKeptZoom = STADIA_MAX_ZOOM,
        quota = KeptTileQuota.STADIA,
        rasterStyleId = MapStyleId.STAMEN_TERRAIN
    ),
    THUNDERFOREST_OUTDOORS(
        storageName = "thunderforest-outdoors",
        maximumKeptZoom = THUNDERFOREST_MAX_ZOOM,
        rasterStyleId = MapStyleId.THUNDERFOREST_OUTDOORS
    );

    fun keeps(z: Int): Boolean = z in 0..maximumKeptZoom

    companion object {
        fun forStorageName(name: String): KeptTileSource? = entries.firstOrNull { it.storageName == name }

        /** The source a raster [style] keeps its tiles in, or `null` when its tiles are never kept. */
        fun forRasterStyle(style: MapStyle): KeptTileSource? = if (style.keepsBrowsedTiles) {
            entries.firstOrNull { it.rasterStyleId == style.id }
        } else {
            null
        }
    }
}

/** One kept tile: which map it belongs to and where it sits in the Web Mercator pyramid. */
data class KeptTileKey(val source: KeptTileSource, val z: Int, val x: Int, val y: Int) {
    val isValid: Boolean
        get() = z in 0..MAX_ZOOM && x >= 0 && y >= 0 && x < (1 shl z) && y < (1 shl z)

    private companion object {
        const val MAX_ZOOM = 24
    }
}

/**
 * What the kept tiles take on this device: in all, per hike, and per map.
 *
 * A tile two hikes share is one file, so it counts once in [totalBytes] and once for each hike in
 * [bytesByHike]. [isMeasured] is false until the store has read what is on disk.
 */
data class KeptTileUsage(
    val totalBytes: Long = 0L,
    val tilesByHike: Map<HikeId, Int> = emptyMap(),
    val bytesByHike: Map<HikeId, Long> = emptyMap(),
    val bytesBySource: Map<KeptTileSource, Long> = emptyMap(),
    val isMeasured: Boolean = false
) {
    fun tileCount(hikeId: HikeId): Int = tilesByHike[hikeId] ?: 0

    fun bytes(hikeId: HikeId): Long = bytesByHike[hikeId] ?: 0L

    fun holds(source: KeptTileSource): Boolean = (bytesBySource[source] ?: 0L) > 0L

    fun isAtCap(hikeId: HikeId): Boolean = tileCount(hikeId) >= KeptTileRules.TILE_CAP_PER_HIKE

    /** What every source sharing [quota] keeps on this device. */
    fun bytes(quota: KeptTileQuota): Long = bytesBySource.entries.filter { it.key.quota == quota }.sumOf { it.value }
}
