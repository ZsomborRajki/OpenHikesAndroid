package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.tan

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
 * The most bytes MapLibre's ambient cache keeps of everything the map drew, every provider's tiles,
 * styles and glyphs together: MapLibre Native's own default (`util::DEFAULT_MAX_CACHE_SIZE`, 50 MiB),
 * which `MapRuntimeConfigurator` sets rather than inherits, because [KeptTileQuota.STADIA] counts it.
 */
const val MAP_CACHE_BYTE_LIMIT = 50L * 1_024L * 1_024L

/**
 * A ceiling the terms of [provider] put on its tiles on one device ([deviceByteLimit]), and the part
 * of it the kept tiles of every [KeptTileSource] that names it may take ([byteLimit]).
 */
enum class KeptTileQuota(val deviceByteLimit: Long, val byteLimit: Long, val provider: MapApiKeySlot) {
    /**
     * Stadia Maps' Terms of Service (effective November 9, 2026), section 8, item 4, allow "caching
     * small amounts of data for offline use in a mobile application" as long as it does "not exceed
     * 100MB cached at a time per device", and their offline guide says "You must limit caching to
     * 100 MB of map tiles per device". Stadia Outdoors and Stamen Terrain share it.
     *
     * Kept tiles are not the only Stadia tiles the app could store. MapLibre's ambient cache holds
     * the tiles the map drew, up to [MAP_CACHE_BYTE_LIMIT] of everything, and draws them offline too.
     * Item 5 allows "standard client-side caching ... for performance reasons" on its own conditions
     * and names no size, so whether the 100 MB counts that cache is not settled by the text. Until
     * Stadia says otherwise the stricter reading holds: kept tiles take at most 45 MB, so with the
     * ambient cache full of Stadia tiles the app stores at most 97,428,800 bytes of them. Map Modes'
     * sample of a Stadia style is never written to disk ([TilePreviewSource.RasterTiles.cachedOnDisk]),
     * so it adds nothing, whatever a tile weighs and whatever key fetched it. The map's own Stadia
     * requests are sent by the app (`MapHttpFetcher` in `:core:map`, on a client derived from the
     * tile client), and that client has no HTTP cache (`MapHttpFetcherTest` checks it), so what they
     * fetch is stored only in MapLibre's ambient cache and the kept tiles, the two terms counted here.
     */
    STADIA(
        deviceByteLimit = 100L * 1_000L * 1_000L,
        byteLimit = 45L * 1_000L * 1_000L,
        provider = MapApiKeySlot.STADIA
    );

    /** The maps whose kept tiles share this allowance, in catalog order. */
    val styles: List<MapStyle>
        get() = MapStyleCatalog.all.filter { it.keepsBrowsedTiles && of(it) == this }

    /**
     * Whether one of [styles] draws for this hiker now ([MapStyleCatalog.renderable]), so tiles are
     * kept, and refused, under this allowance. While none does (OpenHikes Pro locked, or a build
     * without the provider's key) nothing is kept under it, and nothing is said about it.
     */
    fun isDrawable(keys: MapProviderKeys, entitlement: ProEntitlement): Boolean =
        styles.any { MapStyleCatalog.renderable(it.id, keys, entitlement).id == it.id }

    companion object {
        /** The ceiling on [style]'s tiles on one device, by its provider, or `null` when there is none. */
        fun of(style: MapStyle): KeptTileQuota? = style.apiKeySlot?.let { slot ->
            entries.firstOrNull { it.provider == slot }
        }
    }
}

/**
 * The deepest zoom `tiles.openhikes.app` serves the OpenHikes map at (its manifest's `maximumZoom`).
 * Online the map asks for these tiles from camera zoom 15 on and overzooms them deeper, so they are
 * what a hiker reads a trail on; with tiles kept, the map asks for them offline too.
 */
const val OPENHIKES_KEPT_MAX_ZOOM = 15
private const val STADIA_MAX_ZOOM = 20
private const val THUNDERFOREST_MAX_ZOOM = 22

/**
 * A map whose browsed tiles can be kept, and the folder they are kept under. Only maps whose
 * provider's terms allow keeping tiles for offline use are here; each [MapStyle.keepsBrowsedTiles]
 * cites the terms read.
 *
 * The OpenHikes maps share two sources, the basemap and its extras, whatever palette draws them.
 * They are kept up to [maximumKeptZoom], the deepest zoom the OpenHikes server serves: deeper zooms
 * are drawn from those tiles, online and offline alike, so no kept tile is one the map never reads.
 *
 * [keptOnlyUntilFresh] marks a provider whose terms allow keeping a tile only until a fresh copy is
 * downloaded: a fresh copy that cannot be kept in its place takes the kept one with it.
 */
enum class KeptTileSource(
    val storageName: String,
    val maximumKeptZoom: Int,
    val quota: KeptTileQuota? = null,
    val rasterStyleId: String? = null,
    val keptOnlyUntilFresh: Boolean = false
) {
    OPENHIKES_BASEMAP(storageName = "openhikes-basemap", maximumKeptZoom = OPENHIKES_KEPT_MAX_ZOOM),
    OPENHIKES_EXTRAS(storageName = "openhikes-extras", maximumKeptZoom = OPENHIKES_KEPT_MAX_ZOOM),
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

    /**
     * Thunderforest's terms allow retaining tiles "beyond the HTTP Expiry date, until fresh tiles are
     * downloaded".
     */
    THUNDERFOREST_OUTDOORS(
        storageName = "thunderforest-outdoors",
        maximumKeptZoom = THUNDERFOREST_MAX_ZOOM,
        rasterStyleId = MapStyleId.THUNDERFOREST_OUTDOORS,
        keptOnlyUntilFresh = true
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

    companion object {
        private const val MAX_ZOOM = 24
        private const val MAX_MERCATOR_LATITUDE = 85.05112878
        private const val HALF_TURN_DEGREES = 180.0
        private const val FULL_TURN_DEGREES = 360.0

        /** The tile of [source] at zoom [z] that [coordinate] lies in. */
        fun containing(source: KeptTileSource, z: Int, coordinate: GeoCoordinate): KeptTileKey {
            val n = 1 shl z
            val latitude = coordinate.latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
            val radians = latitude * PI / HALF_TURN_DEGREES
            val x = ((coordinate.longitude + HALF_TURN_DEGREES) / FULL_TURN_DEGREES * n).toInt()
            val y = ((1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * n).toInt()
            return KeptTileKey(source, z, x.coerceIn(0, n - 1), y.coerceIn(0, n - 1))
        }
    }
}

/**
 * What the kept tiles take on this device: in all, per hike, and per map; and what an allowance
 * ([KeptTileQuota]) refused to keep.
 *
 * A tile two hikes share is one file, so it counts once in [totalBytes] and once for each hike in
 * [bytesByHike]. [isMeasured] is false until the store has read what is on disk.
 *
 * [refusedByHike] holds, per hike and allowance, the tiles the map drew near the hike that were
 * not kept because the allowance had no room for them, and that the hike has not kept since: the
 * part of the map around it that is missing for that reason alone, and how much of it the room
 * there is now would hold ([KeptTileRefusal]). A hike whose tiles were all kept before the allowance
 * filled has none.
 */
data class KeptTileUsage(
    val totalBytes: Long = 0L,
    val tilesByHike: Map<HikeId, Int> = emptyMap(),
    val bytesByHike: Map<HikeId, Long> = emptyMap(),
    val bytesBySource: Map<KeptTileSource, Long> = emptyMap(),
    val isMeasured: Boolean = false,
    val refusedByHike: Map<HikeId, Map<KeptTileQuota, KeptTileRefusal>> = emptyMap()
) {
    fun tileCount(hikeId: HikeId): Int = tilesByHike[hikeId] ?: 0

    fun bytes(hikeId: HikeId): Long = bytesByHike[hikeId] ?: 0L

    fun holds(source: KeptTileSource): Boolean = (bytesBySource[source] ?: 0L) > 0L

    fun isAtCap(hikeId: HikeId): Boolean = tileCount(hikeId) >= KeptTileRules.TILE_CAP_PER_HIKE

    /** What every source sharing [quota] keeps on this device. */
    fun bytes(quota: KeptTileQuota): Long = bytesBySource.entries.filter { it.key.quota == quota }.sumOf { it.value }

    /** The tiles near [hikeId] that [quota] refused and the hike has not kept since. */
    fun refusedTileCount(hikeId: HikeId, quota: KeptTileQuota): Int = refusedByHike[hikeId]?.get(quota)?.tileCount ?: 0

    /**
     * What is missing around [hikeId] because an allowance [isDrawable] lets the hiker use had no
     * room, or `null` when nothing is. A hike at [KeptTileRules.TILE_CAP_PER_HIKE] has nothing
     * missing for that reason: whatever more it was refused, the cap would refuse too.
     */
    fun shortfall(hikeId: HikeId, isDrawable: (KeptTileQuota) -> Boolean): KeptTileShortfall? {
        val refusals = refusedByHike[hikeId].orEmpty().takeUnless { isAtCap(hikeId) }.orEmpty()
        val quota = KeptTileQuota.entries.firstOrNull { (refusals[it]?.tileCount ?: 0) > 0 && isDrawable(it) }
        val refusal = quota?.let(refusals::get) ?: return null
        return KeptTileShortfall(
            quota = quota,
            tileCount = refusal.tileCount,
            room = refusal.room,
            roomSources = refusal.roomSources,
            othersHoldTiles = refusal.othersHoldTiles
        )
    }

    /**
     * The allowances [isDrawable] lets the hiker use that have no room for any of what they refused
     * some hike: exactly those for which at least one hike's [shortfall] says [KeptTileRoom.NONE].
     */
    fun quotasWithNoRoom(isDrawable: (KeptTileQuota) -> Boolean): Set<KeptTileQuota> = refusedByHike.keys
        .mapNotNullTo(LinkedHashSet()) { hikeId ->
            shortfall(hikeId, isDrawable)?.takeIf { it.room == KeptTileRoom.NONE }?.quota
        }
}

/** How much of what an allowance refused a hike the room the allowance has now would hold. */
enum class KeptTileRoom {
    /** None of it: room has to be freed first. */
    NONE,

    /** Some of it, but not all of it together. */
    SOME,

    /** All of it together. */
    ALL
}

/**
 * The [tileCount] tiles one allowance refused one hike and the hike has not kept since, and how
 * much of them the allowance has room for now ([room]).
 *
 * A missing tile fits when another hike keeps it already (the hike then claims it, which costs no
 * room) or when its size, as it was refused, is no more than what is left of the allowance. [room]
 * is [KeptTileRoom.ALL] when every missing tile fits together, [KeptTileRoom.SOME] when at least one
 * fits but not all together, [KeptTileRoom.NONE] when none does. [roomSources] are the maps whose
 * missing tiles fit, empty with [KeptTileRoom.NONE]. [othersHoldTiles] says whether the allowance
 * holds any tile this hike does not keep, which deleting other hikes' tiles would free; when it does
 * not, only this hike's own tiles are in it.
 */
data class KeptTileRefusal(
    val tileCount: Int,
    val room: KeptTileRoom,
    val roomSources: Set<KeptTileSource>,
    val othersHoldTiles: Boolean
) {
    companion object {
        /**
         * Sums up [missing], each tile with the size it had when refused, against [roomBytes] left
         * in its allowance; [isOnDevice] says whether some hike keeps a tile already.
         */
        fun of(
            missing: Map<KeptTileKey, Long>,
            roomBytes: Long,
            isOnDevice: (KeptTileKey) -> Boolean,
            othersHoldTiles: Boolean
        ): KeptTileRefusal {
            val fitting = missing.filter { (key, size) -> isOnDevice(key) || size <= roomBytes }
            val toWrite = missing.filterKeys { !isOnDevice(it) }.values.sum()
            val room = when {
                fitting.isEmpty() -> KeptTileRoom.NONE
                fitting.size == missing.size && (toWrite == 0L || toWrite <= roomBytes) -> KeptTileRoom.ALL
                else -> KeptTileRoom.SOME
            }
            return KeptTileRefusal(
                tileCount = missing.size,
                room = room,
                roomSources = fitting.keys.mapTo(LinkedHashSet()) { it.source },
                othersHoldTiles = othersHoldTiles
            )
        }
    }
}

/**
 * Part of the map around a hike that is not saved because [quota] had no room for it: [tileCount]
 * tiles the hike has not kept since, as [KeptTileRefusal] sums them up. With [KeptTileRoom.NONE]
 * room has to be freed first: by deleting other hikes' tiles while [othersHoldTiles], and otherwise
 * only this hike's own tiles fill it. Otherwise the tiles that fit, of the maps in [roomSources],
 * can be kept the next time the map downloads them for this hike with *Auto-Save Tiles* on. Nothing
 * is fetched to fill the gap, and a tile MapLibre still holds fresh in its own cache is not
 * downloaded again until that copy expires, so this may take a while and is never promised sooner.
 */
data class KeptTileShortfall(
    val quota: KeptTileQuota,
    val tileCount: Int,
    val room: KeptTileRoom,
    val roomSources: Set<KeptTileSource> = emptySet(),
    val othersHoldTiles: Boolean = true
)
