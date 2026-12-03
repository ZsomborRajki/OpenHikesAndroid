package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.community.CuratedTrailOverpassDecoder
import app.openhikes.core.common.community.OverpassRemarkException
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TileNetworkPurpose
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fallback OpenStreetMap Overpass API source for curated `route=hiking` relations, used only when
 * pre-built `OHTC` trail cells cannot answer and the search area fits within Overpass's 40 km cap.
 */
interface OverpassCuratedTrailDataSource {
    suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome

    suspend fun fetchTrail(relationId: Long): CuratedTrail?

    suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail>

    suspend fun cacheTrails(trails: List<CuratedTrail>)
}

@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
internal class HttpOverpassCuratedTrailDataSource @Inject constructor(
    @ManifestOkHttpClient private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val retryDeadline: OverpassRetryDeadline,
    private val clock: OpenHikesClock,
    @OverpassEndpointUrl private val endpointUrl: String,
    @OverpassCuratedTrailsDir private val cacheDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : OverpassCuratedTrailDataSource {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome =
        withContext(ioDispatcher) {
            if (limit <= 0) return@withContext CuratedTrailOutcome.Trails(emptyList())
            val request = CuratedTrailQuery.overpassAreaRequest(area)
            val boxes = (request as? CuratedTrailQuery.AreaRequest.Boxes)
                ?: return@withContext CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
            val blocked = currentBlockOutage()
            if (blocked != null) return@withContext CuratedTrailOutcome.Failed(blocked)
            if (boxes.singleRequest) {
                querySingleRequest(boxes.boxes, area.center, limit)
            } else {
                queryListingThenGeometry(boxes.boxes, area.center, limit)
            }
        }

    override suspend fun fetchTrail(relationId: Long): CuratedTrail? = withContext(ioDispatcher) {
        if (relationId <= 0L) return@withContext null
        readCachedTrail(relationId)?.let { return@withContext it }
        if (currentBlockOutage() != null) return@withContext null
        val query = CuratedTrailQuery.geometryQuery(listOf(relationId)) ?: return@withContext null
        when (val response = executeOverpass(query)) {
            is HttpOutcome.Bytes -> {
                val trail = runCatching {
                    CuratedTrailOverpassDecoder.fromListingWithLines(response.payload)
                        .firstOrNull { it.relationId == relationId }
                }.getOrNull()
                if (trail != null) saveCachedTrails(listOf(trail))
                trail
            }
            is HttpOutcome.Failed -> null
        }
    }

    override suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> =
        withContext(ioDispatcher) {
            if (limit <= 0 || !cacheDir.isDirectory) return@withContext emptyList()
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
                compareBy<CuratedTrail> { RouteGeometry.distanceMeters(area.center, it.trailhead) }
                    .thenBy { it.relationId }
            ).take(limit)
        }

    override suspend fun cacheTrails(trails: List<CuratedTrail>) {
        if (trails.isEmpty()) return
        withContext(ioDispatcher) {
            saveCachedTrails(trails)
        }
    }

    private fun querySingleRequest(
        boxes: List<CuratedTrailBoundingBox>,
        center: GeoCoordinate,
        limit: Int
    ): CuratedTrailOutcome {
        val query = CuratedTrailQuery.listingWithLinesQuery(boxes)
            ?: return CuratedTrailOutcome.Trails(emptyList())
        return when (val response = executeOverpass(query)) {
            is HttpOutcome.Failed -> CuratedTrailOutcome.Failed(response.outage)
            is HttpOutcome.Bytes -> decodeSingleRequest(response.payload, center, limit)
        }
    }

    private fun decodeSingleRequest(bytes: ByteArray, center: GeoCoordinate, limit: Int): CuratedTrailOutcome = try {
        val trails = CuratedTrailOverpassDecoder.fromListingWithLines(bytes)
            .sortedWith(
                compareBy<CuratedTrail> { RouteGeometry.distanceMeters(center, it.trailhead) }
                    .thenBy { it.relationId }
            )
            .take(limit)
        saveCachedTrails(trails)
        CuratedTrailOutcome.Trails(trails = trails, isComplete = true)
    } catch (remark: OverpassRemarkException) {
        val outage = if (remark.isBusy) CuratedTrailOutage.RATE_LIMITED else CuratedTrailOutage.UNAVAILABLE
        CuratedTrailOutcome.Failed(outage)
    } catch (_: IllegalArgumentException) {
        CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
    }

    private fun queryListingThenGeometry(
        boxes: List<CuratedTrailBoundingBox>,
        center: GeoCoordinate,
        limit: Int
    ): CuratedTrailOutcome {
        val listingQuery = CuratedTrailQuery.listingQuery(boxes)
            ?: return CuratedTrailOutcome.Trails(emptyList())
        return when (val response = executeOverpass(listingQuery)) {
            is HttpOutcome.Failed -> CuratedTrailOutcome.Failed(response.outage)
            is HttpOutcome.Bytes -> resolveListingResponse(response.payload, center, limit)
        }
    }

    private fun resolveListingResponse(
        listingBytes: ByteArray,
        center: GeoCoordinate,
        limit: Int
    ): CuratedTrailOutcome = try {
        val candidates = CuratedTrailOverpassDecoder.fromListing(listingBytes)
            .sortedWith(
                compareBy<app.openhikes.core.model.CuratedListing> {
                    RouteGeometry.distanceMeters(center, it.bounds.center)
                }.thenBy { it.relationId }
            )
            .take(limit.coerceAtMost(CuratedTrailQuery.GEOMETRY_BATCH_LIMIT))
        if (candidates.isEmpty()) {
            CuratedTrailOutcome.Trails(emptyList(), isComplete = true)
        } else {
            resolveCandidateGeometries(candidates.map { it.relationId })
        }
    } catch (remark: OverpassRemarkException) {
        val outage = if (remark.isBusy) CuratedTrailOutage.RATE_LIMITED else CuratedTrailOutage.UNAVAILABLE
        CuratedTrailOutcome.Failed(outage)
    } catch (_: IllegalArgumentException) {
        CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
    }

    private fun resolveCandidateGeometries(orderedIds: List<Long>): CuratedTrailOutcome {
        val resolved = LinkedHashMap<Long, CuratedTrail>()
        val missingIds = ArrayList<Long>()
        for (id in orderedIds) {
            val cached = readCachedTrail(id)
            if (cached != null) resolved[id] = cached else missingIds.add(id)
        }
        val geomQuery = missingIds.takeIf { it.isNotEmpty() }?.let(CuratedTrailQuery::geometryQuery)
        return if (geomQuery == null) {
            CuratedTrailOutcome.Trails(orderedIds.mapNotNull(resolved::get), isComplete = true)
        } else {
            when (val response = executeOverpass(geomQuery)) {
                is HttpOutcome.Failed -> if (resolved.isNotEmpty()) {
                    CuratedTrailOutcome.Trails(
                        trails = orderedIds.mapNotNull(resolved::get),
                        isComplete = false,
                        outage = response.outage
                    )
                } else {
                    CuratedTrailOutcome.Failed(response.outage)
                }
                is HttpOutcome.Bytes -> decodeGeometryBatch(response.payload, orderedIds, missingIds, resolved)
            }
        }
    }

    private fun decodeGeometryBatch(
        bytes: ByteArray,
        orderedIds: List<Long>,
        missingIds: List<Long>,
        resolved: MutableMap<Long, CuratedTrail>
    ): CuratedTrailOutcome = try {
        val completion = CuratedTrailOverpassDecoder.fromGeometry(bytes, missingIds.toSet())
        saveCachedTrails(completion.trails)
        for (trail in completion.trails) {
            resolved[trail.relationId] = trail
        }
        CuratedTrailOutcome.Trails(
            trails = orderedIds.mapNotNull(resolved::get),
            isComplete = true
        )
    } catch (remark: OverpassRemarkException) {
        val outage = if (remark.isBusy) CuratedTrailOutage.RATE_LIMITED else CuratedTrailOutage.UNAVAILABLE
        if (resolved.isNotEmpty()) {
            CuratedTrailOutcome.Trails(orderedIds.mapNotNull(resolved::get), isComplete = false, outage = outage)
        } else {
            CuratedTrailOutcome.Failed(outage)
        }
    } catch (_: IllegalArgumentException) {
        if (resolved.isNotEmpty()) {
            CuratedTrailOutcome.Trails(
                orderedIds.mapNotNull(resolved::get),
                isComplete = false,
                outage = CuratedTrailOutage.UNAVAILABLE
            )
        } else {
            CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
        }
    }

    private fun executeOverpass(query: String): HttpOutcome = try {
        val body = FormBody.Builder().add("data", query).build()
        val request = Request.Builder().url(endpointUrl).post(body).build()
        httpClient.newCall(request).execute().use { response ->
            when (response.code) {
                HTTP_OK -> HttpOutcome.Bytes(response.body.bytes())
                RetryAfterParser.HTTP_TOO_MANY_REQUESTS, HTTP_GATEWAY_TIMEOUT -> {
                    retryDeadline.recordRateLimit(
                        retryAfterHeader = response.header(RETRY_AFTER_HEADER),
                        statusCode = response.code
                    )
                    HttpOutcome.Failed(CuratedTrailOutage.RATE_LIMITED)
                }
                else -> HttpOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
            }
        }
    } catch (_: IOException) {
        val outage = if (tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed) {
            CuratedTrailOutage.UNAVAILABLE
        } else {
            CuratedTrailOutage.OFFLINE
        }
        HttpOutcome.Failed(outage)
    }

    private fun currentBlockOutage(): CuratedTrailOutage? = when {
        !tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed -> CuratedTrailOutage.OFFLINE
        retryDeadline.isCoolingDown() -> CuratedTrailOutage.RATE_LIMITED
        else -> null
    }

    private fun readCachedTrail(relationId: Long): CuratedTrail? {
        val file = safeTrailFile(relationId)?.takeIf {
            it.isFile && (clock.nowEpochMillis() - it.lastModified()) in 0L..CACHE_LIFETIME_MILLIS
        }
        return file?.let {
            runCatching { json.decodeFromString<CachedTrailRecord>(it.readText()).toDomain() }.getOrNull()
        }
    }

    private fun saveCachedTrails(trails: List<CuratedTrail>) {
        if (trails.isEmpty()) return
        runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val now = clock.nowEpochMillis()
            for (trail in trails) {
                val target = safeTrailFile(trail.relationId) ?: continue
                writeAtomically(target, json.encodeToString(CachedTrailRecord.from(trail)).encodeToByteArray(), now)
            }
            trimCache()
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray, timestampMillis: Long) {
        var tempFile: File? = null
        runCatching {
            val uniqueTmp = Files.createTempFile(cacheDir.toPath(), "${target.name}.", ".tmp").toFile()
            tempFile = uniqueTmp
            FileOutputStream(uniqueTmp).use { out ->
                out.write(bytes)
                out.flush()
            }
            uniqueTmp.setLastModified(timestampMillis)
            try {
                Files.move(
                    uniqueTmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(uniqueTmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            tempFile = null
        }.onFailure { tempFile?.delete() }
    }

    private fun trimCache() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(CACHE_EXT) } ?: return
        if (files.size <= MAX_CACHED_TRAILS) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_TRAILS)
            .forEach { it.delete() }
    }

    private fun safeTrailFile(relationId: Long): File? =
        if (relationId > 0L) File(cacheDir, "rel_$relationId$CACHE_EXT") else null

    private sealed interface HttpOutcome {
        data class Bytes(val payload: ByteArray) : HttpOutcome

        data class Failed(val outage: CuratedTrailOutage) : HttpOutcome
    }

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
        fun toDomain(): CuratedTrail {
            val route = latitudes.indices.mapNotNull { i ->
                val lat = latitudes[i]
                val lon = longitudes.getOrNull(i) ?: return@mapNotNull null
                RouteCoordinate(latitude = lat, longitude = lon)
            }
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
            fun from(trail: CuratedTrail): CachedTrailRecord = CachedTrailRecord(
                relationId = trail.relationId,
                title = trail.title,
                latitudes = trail.route.map { it.latitude },
                longitudes = trail.route.map { it.longitude },
                distanceMeters = trail.distanceMeters,
                trailheadLat = trail.trailhead.latitude,
                trailheadLon = trail.trailhead.longitude,
                bounds = trail.bounds,
                facts = trail.facts,
                notes = trail.notes
            )
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "overpass_curated_trails"
        const val MAX_CACHED_TRAILS = 200
        private const val CACHE_EXT = ".json"
        private const val CACHE_LIFETIME_MILLIS = 30L * 24L * 60L * 60L * 1000L
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private const val HTTP_OK = 200
        private const val HTTP_GATEWAY_TIMEOUT = 504
    }
}
