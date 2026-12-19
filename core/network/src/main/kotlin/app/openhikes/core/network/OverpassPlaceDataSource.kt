package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.places.TrailPointDecoding
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.NearestTrailPoints
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.model.isShownAmong
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Fallback OpenStreetMap Overpass API place search used only when pre-built `OHPS` squares do not
 * cover the search area or could not be reached.
 */
interface OverpassPlaceDataSource {
    suspend fun queryPlaces(boxes: List<PlaceSearchBox>, symbols: Set<TrailPlaceSymbol>): TrailPointSearchResult

    /**
     * Places an earlier answer left on disk within [area], of [symbols] (and any drawn as no known
     * symbol), nearest its center and at most [limit]; filtered before the limit is spent.
     */
    suspend fun readCachedPlaces(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>, limit: Int): List<TrailPoint>
}

@Singleton
internal class HttpOverpassPlaceDataSource @Inject constructor(
    private val overpassClient: OverpassClient,
    private val clock: OpenHikesClock,
    @OverpassPlacesDir private val cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : OverpassPlaceDataSource {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun queryPlaces(
        boxes: List<PlaceSearchBox>,
        symbols: Set<TrailPlaceSymbol>
    ): TrailPointSearchResult = withContext(ioDispatcher) {
        val query = TrailPointQuery.overpassQuery(boxes, symbols)
            ?: return@withContext TrailPointSearchResult.Places(emptyList())
        when (
            val outcome = overpassClient.execute(query) { bytes ->
                TrailPointDecoding.decodeOverpassResponse(bytes, symbols)
            }
        ) {
            is OverpassOutcome.Failed -> TrailPointSearchResult.Failed(outcome.failure.toPlaceSearchOutage())
            is OverpassOutcome.Success -> {
                saveToCache(outcome.value)
                TrailPointSearchResult.Places(outcome.value)
            }
        }
    }

    override suspend fun readCachedPlaces(
        area: PlaceSearchArea,
        symbols: Set<TrailPlaceSymbol>,
        limit: Int
    ): List<TrailPoint> = withContext(ioDispatcher) {
        if (limit <= 0 || symbols.isEmpty() || !cacheDir.isDirectory) return@withContext emptyList()
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(CACHE_EXT) }
            ?: return@withContext emptyList()
        // Listing order is the file system's; sorting by name keeps ties at one distance stable.
        files.sortBy { it.name }
        val now = clock.nowEpochMillis()
        val nearest = NearestTrailPoints(area.center, limit)
        for (file in files) {
            ensureActive()
            val age = now - file.lastModified()
            val cached = if (age in 0L..CACHE_LIFETIME_MILLIS) {
                runCatching { json.decodeFromString<CachedPlaceRecord>(file.readText()) }.getOrNull()
            } else {
                null
            }
            val place = cached?.toTrailPoint()
            if (place != null && place.isShownAmong(symbols) && area.contains(place.coordinate)) {
                nearest.offer(place)
            }
        }
        nearest.nearestFirst()
    }

    private fun saveToCache(places: List<TrailPoint>) {
        if (places.isEmpty()) return
        runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val now = clock.nowEpochMillis()
            for (place in places) {
                val osm = place.osm
                if (osm != null && osm.elementType in TrailPlaceOsm.ELEMENT_TYPES && osm.elementId > 0L) {
                    val file = File(cacheDir, "${osm.elementType}_${osm.elementId}$CACHE_EXT")
                    file.writeText(json.encodeToString(CachedPlaceRecord.from(place)))
                    file.setLastModified(now)
                }
            }
            trimCache()
        }
    }

    private fun trimCache() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(CACHE_EXT) } ?: return
        if (files.size <= MAX_CACHED_PLACES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_PLACES)
            .forEach { it.delete() }
    }

    @Serializable
    private data class CachedPlaceRecord(
        val id: String,
        val latitude: Double,
        val longitude: Double,
        val name: String,
        val symbol: String?,
        val osm: TrailPlaceOsm?
    ) {
        fun toTrailPoint(): TrailPoint = TrailPoint(
            id = id,
            hikeId = HikeId("unassigned"),
            coordinate = GeoCoordinate(latitude = latitude, longitude = longitude),
            name = name,
            symbol = symbol,
            osm = osm
        )

        companion object {
            fun from(place: TrailPoint): CachedPlaceRecord = CachedPlaceRecord(
                id = place.id,
                latitude = place.coordinate.latitude,
                longitude = place.coordinate.longitude,
                name = place.name,
                symbol = place.symbol,
                osm = place.osm
            )
        }
    }

    companion object {
        const val DEFAULT_ENDPOINT = OverpassClient.DEFAULT_ENDPOINT
        const val CACHE_DIR_NAME = "overpass_places_cache"
        private const val CACHE_EXT = ".json"
        private const val MAX_CACHED_PLACES = 500
        private const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
    }
}
