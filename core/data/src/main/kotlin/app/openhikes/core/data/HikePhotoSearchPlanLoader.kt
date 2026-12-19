package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Loads transactionally consistent route and walk snapshots for photo placement and discovery,
 * revalidating selection-scoped [HikePhotoSearchPlan] instances via lightweight fingerprints
 * without caching plans across selections.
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
    private data class RoutePlanSource(val route: List<RouteCoordinate>, val walks: List<HikeWalk>)

    inner class SelectionScope(private val hikeId: HikeId) {
        private var cached: HikePhotoSearchPlan? = null

        suspend fun resolveCurrent(): HikePhotoSearchPlan? {
            val source = loadSource(hikeId)
            val resolved = if (source == null) {
                null
            } else {
                val existing = cached
                val matchesExisting = existing != null &&
                    withContext(defaultDispatcher) {
                        HikePhotoSearchPlan.fingerprint(source.route, source.walks) == existing.fingerprint
                    }
                if (matchesExisting) {
                    existing
                } else {
                    withContext(defaultDispatcher) { buildSearchPlan(source.route, source.walks) }
                }
            }
            cached = resolved
            return resolved
        }
    }

    fun newSelection(hikeId: HikeId): SelectionScope = SelectionScope(hikeId)

    suspend fun readFingerprint(hikeId: HikeId): Long? {
        val source = loadSource(hikeId) ?: return null
        return withContext(defaultDispatcher) {
            HikePhotoSearchPlan.fingerprint(source.route, source.walks)
        }
    }

    private suspend fun loadSource(hikeId: HikeId): RoutePlanSource? {
        val snapshot = database.withTransaction {
            hikeDao.getHikeById(hikeId.value) ?: return@withTransaction null
            hikeDao.getRouteChunks(hikeId.value) to hikeWalkDao.getByHikeId(hikeId.value)
        } ?: return null
        return withContext(defaultDispatcher) {
            val (chunks, walkEntities) = snapshot
            val route = RouteBlobCodec.decodeChunksOrEmpty(
                chunks.sortedBy { it.chunkIndex }.map { it.chunkBlob }
            )
            RoutePlanSource(route = route, walks = walkEntities.map { it.toDomain() })
        }
    }
}
