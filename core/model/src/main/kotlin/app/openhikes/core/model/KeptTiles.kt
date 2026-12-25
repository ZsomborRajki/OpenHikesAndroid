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
 * The deepest zoom `tiles.openhikes.app` serves the OpenHikes map at (its manifest's `maximumZoom`).
 * Online the map asks for these tiles from camera zoom 15 on and overzooms them deeper, so they are
 * what a hiker reads a trail on; the map asks for them offline too.
 */
const val OPENHIKES_KEPT_MAX_ZOOM = 15

/**
 * A map whose browsed tiles can be kept, and the folder they are kept under. Only maps whose
 * provider's terms allow keeping tiles for offline use keep them; each [MapStyle.keepsBrowsedTiles]
 * cites the terms read.
 *
 * The OpenHikes maps share two sources, the basemap and its extras, whatever palette draws them.
 * They are kept up to [maximumKeptZoom], the deepest zoom the OpenHikes server serves: deeper zooms
 * are drawn from those tiles, online and offline alike, so no kept tile is one the map never reads.
 * The squares of Hiking Routes and the terrain relief are not kept.
 */
enum class KeptTileSource(val storageName: String, val maximumKeptZoom: Int) {
    OPENHIKES_BASEMAP(storageName = "openhikes-basemap", maximumKeptZoom = OPENHIKES_KEPT_MAX_ZOOM),
    OPENHIKES_EXTRAS(storageName = "openhikes-extras", maximumKeptZoom = OPENHIKES_KEPT_MAX_ZOOM);

    fun keeps(z: Int): Boolean = z in 0..maximumKeptZoom

    companion object {
        fun forStorageName(name: String): KeptTileSource? = entries.firstOrNull { it.storageName == name }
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
    val isMeasured: Boolean = false,
    /** Some claims could not be read, so [totalBytes] is a lower bound, even when zero. */
    val hasUnreadClaims: Boolean = false
) {
    fun tileCount(hikeId: HikeId): Int = tilesByHike[hikeId] ?: 0

    fun bytes(hikeId: HikeId): Long = bytesByHike[hikeId] ?: 0L

    fun isAtCap(hikeId: HikeId): Boolean = tileCount(hikeId) >= KeptTileRules.TILE_CAP_PER_HIKE
}
