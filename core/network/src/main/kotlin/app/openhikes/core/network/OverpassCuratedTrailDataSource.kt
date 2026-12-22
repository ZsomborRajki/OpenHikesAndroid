package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.community.CuratedTrailOverpassDecoder
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedListing
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Fallback OpenStreetMap Overpass API source for curated `route=hiking` relations, used only when
 * pre-built `OHTC` trail cells cannot answer and the search area fits within Overpass's 40 km cap.
 */
interface OverpassCuratedTrailDataSource {
    suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome

    suspend fun fetchTrail(relationId: Long): CuratedTrailLookup

    suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail>

    suspend fun cacheTrails(trails: List<CuratedTrail>)
}

@Singleton
internal class HttpOverpassCuratedTrailDataSource @Inject constructor(
    private val overpassClient: OverpassClient,
    private val clock: OpenHikesClock,
    @OverpassCuratedTrailsDir private val cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : OverpassCuratedTrailDataSource {
    private val json = Json { ignoreUnknownKeys = true }
    private val directory = CacheDirectory(cacheDir, CACHE_EXT, clock)

    override suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome =
        withContext(ioDispatcher) {
            if (limit <= 0) return@withContext CuratedTrailOutcome.Trails(emptyList())
            val request = CuratedTrailQuery.overpassAreaRequest(area)
            val boxes = (request as? CuratedTrailQuery.AreaRequest.Boxes)
                ?: return@withContext CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
            if (boxes.singleRequest) {
                querySingleRequest(boxes.boxes, area.center, limit)
            } else {
                queryListingThenGeometry(boxes.boxes, area.center, limit)
            }
        }

    override suspend fun fetchTrail(relationId: Long): CuratedTrailLookup = withContext(ioDispatcher) {
        if (relationId <= 0L) return@withContext CuratedTrailLookup.NotFound
        readCachedTrail(relationId)?.let { return@withContext CuratedTrailLookup.Found(it) }
        val query = CuratedTrailQuery.geometryQuery(listOf(relationId))
            ?: return@withContext CuratedTrailLookup.NotFound
        when (
            val outcome = overpassClient.execute(query, CuratedTrailQuery.GEOMETRY_TIMEOUT_SECONDS) { bytes ->
                CuratedTrailOverpassDecoder.fromListingWithLines(bytes).firstOrNull { it.relationId == relationId }
            }
        ) {
            is OverpassOutcome.Success -> when (val trail = outcome.value) {
                null -> CuratedTrailLookup.NotFound
                else -> {
                    saveCachedTrails(listOf(trail))
                    CuratedTrailLookup.Found(trail)
                }
            }
            is OverpassOutcome.Failed -> CuratedTrailLookup.Failed(outcome.failure.toCuratedTrailOutage())
        }
    }

    override suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> =
        withContext(ioDispatcher) {
            if (limit <= 0) return@withContext emptyList()
            directory.open()
            if (!cacheDir.isDirectory) return@withContext emptyList()
            val boxes = CuratedTrailQuery.searchBoxes(area)
            val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(CACHE_EXT) }
                ?: return@withContext emptyList()
            val now = clock.nowEpochMillis()
            files.mapNotNull { file ->
                val age = now - file.lastModified()
                val trail = if (age in 0L..CACHE_LIFETIME_MILLIS) {
                    runCatching { json.decodeFromString<CachedTrailRecord>(file.readText()).toDomain() }.getOrNull()
                } else {
                    null
                }
                trail?.takeIf { candidate -> boxes.any { box -> candidate.bounds.intersects(box) } }
            }.sortedWith(
                compareBy<CuratedTrail> { RouteGeometry.distanceMeters(area.center, it.pinCoordinate) }
                    .thenBy { it.relationId }
            ).take(limit)
        }

    override suspend fun cacheTrails(trails: List<CuratedTrail>) {
        if (trails.isEmpty()) return
        withContext(ioDispatcher) {
            saveCachedTrails(trails)
        }
    }

    private suspend fun querySingleRequest(
        boxes: List<CuratedTrailBoundingBox>,
        center: GeoCoordinate,
        limit: Int
    ): CuratedTrailOutcome {
        val query = CuratedTrailQuery.listingWithLinesQuery(boxes)
            ?: return CuratedTrailOutcome.Trails(emptyList())
        return when (
            val outcome = overpassClient.execute(
                query = query,
                serverTimeoutSeconds = CuratedTrailQuery.LISTING_TIMEOUT_SECONDS,
                decode = CuratedTrailOverpassDecoder::fromListingWithLines
            )
        ) {
            is OverpassOutcome.Failed -> CuratedTrailOutcome.Failed(outcome.failure.toCuratedTrailOutage())
            is OverpassOutcome.Success -> {
                currentCoroutineContext().ensureActive()
                val trails = outcome.value
                    .sortedWith(
                        compareBy<CuratedTrail> { RouteGeometry.distanceMeters(center, it.pinCoordinate) }
                            .thenBy { it.relationId }
                    )
                    .take(limit)
                saveCachedTrails(trails)
                CuratedTrailOutcome.Trails(trails = trails, isComplete = true)
            }
        }
    }

    private suspend fun queryListingThenGeometry(
        boxes: List<CuratedTrailBoundingBox>,
        center: GeoCoordinate,
        limit: Int
    ): CuratedTrailOutcome {
        val listingQuery = CuratedTrailQuery.listingQuery(boxes)
            ?: return CuratedTrailOutcome.Trails(emptyList())
        return when (
            val outcome = overpassClient.execute(
                query = listingQuery,
                serverTimeoutSeconds = CuratedTrailQuery.LISTING_TIMEOUT_SECONDS,
                decode = CuratedTrailOverpassDecoder::fromListing
            )
        ) {
            is OverpassOutcome.Failed -> CuratedTrailOutcome.Failed(outcome.failure.toCuratedTrailOutage())
            is OverpassOutcome.Success -> {
                currentCoroutineContext().ensureActive()
                resolveListingCandidates(outcome.value, center, limit)
            }
        }
    }

    private suspend fun resolveListingCandidates(
        listings: List<CuratedListing>,
        center: GeoCoordinate,
        limit: Int
    ): CuratedTrailOutcome {
        val candidates = listings
            .sortedWith(
                compareBy<CuratedListing> { RouteGeometry.distanceMeters(center, it.bounds.center) }
                    .thenBy { it.relationId }
            )
            .distinctBy { it.relationId }
            .take(limit.coerceAtMost(CuratedTrailQuery.GEOMETRY_BATCH_LIMIT))
        return if (candidates.isEmpty()) {
            CuratedTrailOutcome.Trails(emptyList(), isComplete = true)
        } else {
            resolveCandidateGeometries(candidates)
        }
    }

    private suspend fun resolveCandidateGeometries(candidates: List<CuratedListing>): CuratedTrailOutcome {
        val resolved = LinkedHashMap<Long, CuratedTrail>()
        val missingIds = ArrayList<Long>()
        for (candidate in candidates) {
            val cached = readCachedTrail(candidate.relationId)
            if (cached != null) resolved[candidate.relationId] = cached else missingIds.add(candidate.relationId)
        }
        val geomQuery = missingIds.takeIf { it.isNotEmpty() }?.let(CuratedTrailQuery::geometryQuery)
        return if (geomQuery == null) {
            CuratedTrailOutcome.Trails(candidates.mapNotNull { resolved[it.relationId] }, isComplete = true)
        } else {
            currentCoroutineContext().ensureActive()
            val outcome = overpassClient.execute(geomQuery, CuratedTrailQuery.GEOMETRY_TIMEOUT_SECONDS) { bytes ->
                CuratedTrailOverpassDecoder.fromGeometry(bytes, missingIds.toSet())
            }
            currentCoroutineContext().ensureActive()
            when (outcome) {
                is OverpassOutcome.Failed -> {
                    val outage = outcome.failure.toCuratedTrailOutage()
                    val trails = candidates.map { candidate ->
                        resolved[candidate.relationId] ?: CuratedTrailOverpassDecoder.toListedOnlyTrail(candidate)
                    }
                    CuratedTrailOutcome.Trails(
                        trails = trails,
                        isComplete = false,
                        outage = outage
                    )
                }
                is OverpassOutcome.Success -> {
                    val completion = outcome.value
                    saveCachedTrails(completion.trails)
                    for (trail in completion.trails) {
                        resolved[trail.relationId] = trail
                    }
                    CuratedTrailOutcome.Trails(
                        trails = candidates.mapNotNull { resolved[it.relationId] },
                        isComplete = true
                    )
                }
            }
        }
    }

    private fun readCachedTrail(relationId: Long): CuratedTrail? {
        directory.open()
        val file = safeTrailFile(relationId)?.takeIf {
            it.isFile && (clock.nowEpochMillis() - it.lastModified()) in 0L..CACHE_LIFETIME_MILLIS
        }
        return file?.let {
            runCatching { json.decodeFromString<CachedTrailRecord>(it.readText()).toDomain() }.getOrNull()
        }
    }

    private fun saveCachedTrails(trails: List<CuratedTrail>) {
        val cacheable = trails.mapNotNull { trail ->
            val name = trailName(trail.relationId) ?: return@mapNotNull null
            val record = CachedTrailRecord.from(trail) ?: return@mapNotNull null
            name to record
        }
        if (cacheable.isEmpty()) return
        for ((name, record) in cacheable) {
            val encoded = runCatching { json.encodeToString(record) }.getOrNull()
            if (encoded != null) directory.write(name, encoded.encodeToByteArray())
        }
        directory.trim(MAX_CACHED_TRAILS)
    }

    private fun safeTrailFile(relationId: Long): File? = trailName(relationId)?.let(directory::file)

    private fun trailName(relationId: Long): String? = if (relationId > 0L) "rel_$relationId" else null

    @Serializable
    private data class CachedTrailRecord(
        val relationId: Long,
        val title: String,
        val latitudes: List<Double>,
        val longitudes: List<Double>,
        val distanceMeters: Double,
        val trailheadLat: Double,
        val trailheadLon: Double,
        val bounds: CuratedTrailBoundingBox,
        val facts: CuratedTrailFacts,
        val notes: String? = null
    ) {
        fun toDomain(): CuratedTrail? {
            val route = latitudes.indices.mapNotNull { i ->
                val lat = latitudes[i]
                val lon = longitudes.getOrNull(i) ?: return@mapNotNull null
                RouteCoordinate(latitude = lat, longitude = lon)
            }
            if (route.size < 2 || !distanceMeters.isFinite() || distanceMeters <= 0.0) return null
            return CuratedTrail(
                relationId = relationId,
                title = title,
                route = route,
                distanceMeters = distanceMeters,
                trailhead = GeoCoordinate(latitude = trailheadLat, longitude = trailheadLon),
                bounds = bounds,
                facts = facts,
                notes = notes
            )
        }

        companion object {
            fun from(trail: CuratedTrail): CachedTrailRecord? {
                val trailhead = trail.trailhead
                val hasValidDistance = trail.distanceMeters.isFinite() && trail.distanceMeters > 0.0
                return if (trailhead == null || !trail.hasRoute || !hasValidDistance) {
                    null
                } else {
                    CachedTrailRecord(
                        relationId = trail.relationId,
                        title = trail.title,
                        latitudes = trail.route.map { it.latitude },
                        longitudes = trail.route.map { it.longitude },
                        distanceMeters = trail.distanceMeters,
                        trailheadLat = trailhead.latitude,
                        trailheadLon = trailhead.longitude,
                        bounds = trail.bounds,
                        facts = trail.facts,
                        notes = trail.notes
                    )
                }
            }
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "overpass_curated_trails"
        const val MAX_CACHED_TRAILS = 200
        private const val CACHE_EXT = ".json"
        private const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
    }
}
