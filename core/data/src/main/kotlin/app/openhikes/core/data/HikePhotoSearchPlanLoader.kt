package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Loads a hike's route and walks for photo placement and discovery, and keeps the indexed
 * [HikePhotoSearchPlan] for one photo selection only ([SelectionScope]), never across selections.
 *
 * Building a plan profiles the whole route, while [HikePhotoSearchPlan.fingerprint] only hashes
 * what affects placement (geometry, times, pause boundaries, walk coverage; not elevation). So a
 * selection builds one plan and revalidates it after every suspension with a fresh fingerprint,
 * building again only when that changed, and discovery compares fingerprints without building.
 * Measured in the compiled `:core:model` on JDK 21 (`ThreadMXBean` allocations on the calling
 * thread after three warm-ups, a 50,000-point timed route): 20 profiled builds allocated about
 * 371 MB, one build and nine fingerprints about 18 MB, and ten fingerprints alone 320 bytes.
 *
 * A fingerprint read outside a transaction can be stale by the time a photo row is written, so
 * every pinned photo is inserted through [insertIfUnchanged], which hashes the route and walks
 * again inside the insert's own transaction.
 */
internal class HikePhotoSearchPlanLoader(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val hikeWalkDao: HikeWalkDao,
    private val defaultDispatcher: CoroutineDispatcher,
    private val buildSearchPlan: (List<RouteCoordinate>, List<HikeWalk>) -> HikePhotoSearchPlan = { route, walks ->
        HikePhotoSearchPlan.build(route = route, walks = walks, profileRoute = true)
    }
) {
    private class RoutePlanRows(val chunks: List<HikeRouteChunkEntity>, val walks: List<HikeWalkEntity>)

    private class RoutePlanSource(val route: List<RouteCoordinate>, val walks: List<HikeWalk>)

    inner class SelectionScope(private val hikeId: HikeId) {
        private var cached: HikePhotoSearchPlan? = null

        suspend fun resolveCurrent(): HikePhotoSearchPlan? {
            val rows = database.withTransaction { readRows(hikeId) }
            val resolved = if (rows == null) {
                null
            } else {
                withContext(defaultDispatcher) {
                    val source = decode(rows)
                    val existing = cached
                    if (existing != null && fingerprint(source) == existing.fingerprint) {
                        existing
                    } else {
                        buildSearchPlan(source.route, source.walks)
                    }
                }
            }
            cached = resolved
            return resolved
        }
    }

    fun newSelection(hikeId: HikeId): SelectionScope = SelectionScope(hikeId)

    /**
     * Runs [insert] in one transaction with a fresh read of the hike's route and walks, only when
     * the hike still exists and its placement fingerprint is still [expectedFingerprint]; returns
     * null otherwise, so the caller places the photo again or discovery asks again.
     */
    suspend fun <T : Any> insertIfUnchanged(hikeId: HikeId, expectedFingerprint: Long, insert: suspend () -> T): T? =
        database.withTransaction {
            val rows = readRows(hikeId)
            if (rows != null && fingerprint(decode(rows)) == expectedFingerprint) insert() else null
        }

    private suspend fun readRows(hikeId: HikeId): RoutePlanRows? {
        hikeDao.getHikeById(hikeId.value) ?: return null
        return RoutePlanRows(hikeDao.getRouteChunks(hikeId.value), hikeWalkDao.getByHikeId(hikeId.value))
    }

    private fun decode(rows: RoutePlanRows): RoutePlanSource = RoutePlanSource(
        route = RouteBlobCodec.decodeChunksOrEmpty(rows.chunks.sortedBy { it.chunkIndex }.map { it.chunkBlob }),
        walks = rows.walks.map { it.toDomain() }
    )

    private fun fingerprint(source: RoutePlanSource): Long = HikePhotoSearchPlan.fingerprint(source.route, source.walks)
}
