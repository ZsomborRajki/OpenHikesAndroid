package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.model.HikeElevationFill
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeTrailBreakdowns
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.TrailWalkRecord
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Writes what is worked out about a saved hike's line after the fact: the heights a line without them
 * is given, and the surface and difficulty it passes over. Both are for one exact line, so each is
 * written only while the hike still has the line it was worked out from.
 */
internal class HikeElevationFillStore(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher
) {
    suspend fun saveTrailBreakdowns(
        hikeId: HikeId,
        expectedRouteRevision: String,
        breakdowns: HikeTrailBreakdowns
    ): Result<Boolean> = withContext(ioDispatcher) {
        if (breakdowns.isEmpty) return@withContext Result.success(false)
        runCatching {
            database.withTransaction {
                val existing = hikeDao.getHikeById(hikeId.value) ?: return@withTransaction false
                val chunks = hikeDao.getRouteChunks(hikeId.value)
                val currentRoute = RouteBlobCodec.decodeChunksOrEmpty(
                    chunks.sortedBy { it.chunkIndex }.map { it.chunkBlob }
                )
                if (TrailWalkRecord.routeRevision(currentRoute) != expectedRouteRevision) {
                    return@withTransaction false
                }
                val nextSurface = breakdowns.surface?.toStoredMeters()?.let(::encodeBreakdownMeters)
                    ?: existing.surfaceMetersJson
                val nextDifficulty = breakdowns.difficulty?.toStoredMeters()?.let(::encodeBreakdownMeters)
                    ?: existing.difficultyMetersJson
                hikeDao.updateTrailBreakdowns(hikeId.value, nextSurface, nextDifficulty) > 0
            }
        }
    }

    suspend fun fillHikeElevation(hikeId: HikeId, samples: RouteHeightSamples): Result<Boolean> =
        withContext(ioDispatcher) {
            val failSave = shouldFailFirstSave()
            if (failSave) {
                return@withContext Result.failure(IOException("Simulated elevation fill save failure"))
            }
            runCatching {
                val existing = hikeDao.getHikeById(hikeId.value) ?: return@runCatching false
                if (existing.isRecording) return@runCatching false
                val prepared = prepareElevationFill(existing, hikeDao.getRouteChunks(existing.id), samples)
                    ?: return@runCatching false
                currentCoroutineContext().ensureActive()
                commitElevationFill(hikeId, samples, prepared)
            }
        }

    private suspend fun prepareElevationFill(
        existing: HikeEntity,
        chunks: List<HikeRouteChunkEntity>,
        samples: RouteHeightSamples
    ): PreparedElevationFill? = withContext(defaultDispatcher) {
        val route = RouteBlobCodec.decodeChunksOrEmpty(chunks.map { it.chunkBlob })
        if (!HikeElevationFill.needsHeights(route)) return@withContext null
        // Interpolation leaves the line untouched if any coordinate or pause boundary changed.
        val filledRoute = samples.interpolating(route)
        if (HikeElevationFill.needsHeights(filledRoute)) return@withContext null
        PreparedElevationFill(
            sourceChunks = chunks,
            stats = HikeRouteStatistics.from(existing.distanceMeters, filledRoute),
            filledElevationRevision = RouteElevationRevision.of(filledRoute),
            newChunks = RouteBlobCodec.encodeChunked(filledRoute).mapIndexed { index, blob ->
                HikeRouteChunkEntity(hikeId = existing.id, chunkIndex = index, chunkBlob = blob)
            }
        )
    }

    private suspend fun commitElevationFill(
        hikeId: HikeId,
        samples: RouteHeightSamples,
        prepared: PreparedElevationFill
    ): Boolean = withContext(NonCancellable + ioDispatcher) {
        val committed = database.withTransaction {
            val existing = hikeDao.getHikeById(hikeId.value) ?: return@withTransaction null
            if (existing.isRecording) return@withTransaction null
            val chunks = hikeDao.getRouteChunks(existing.id)
            // A symmetric reversal can change times and provenance without changing the geometry revision.
            // Rebuild from the edited points under the write lock only when the original chunks changed.
            val fill = if (sameRouteChunks(prepared.sourceChunks, chunks)) {
                prepared
            } else {
                prepareElevationFill(existing, chunks, samples) ?: return@withTransaction null
            }
            if (hikeDao.updateExistingHikeWithRoute(existing, fill.newChunks)) fill else null
        } ?: return@withContext false
        syncFilledElevationCacheIfUnchanged(hikeId, committed)
        true
    }

    private suspend fun syncFilledElevationCacheIfUnchanged(hikeId: HikeId, prepared: PreparedElevationFill) {
        val latest = hikeDao.getHikeById(hikeId.value) ?: return
        val latestChunks = hikeDao.getRouteChunks(latest.id)
        val latestElevationRevision = withContext(NonCancellable + defaultDispatcher) {
            val latestRoute = RouteBlobCodec.decodeChunksOrEmpty(
                latestChunks.sortedBy { it.chunkIndex }.map { it.chunkBlob }
            )
            RouteElevationRevision.of(latestRoute)
        }
        val currentChunks = hikeDao.getRouteChunks(latest.id)
        val stillMatches = latestElevationRevision == prepared.filledElevationRevision &&
            hikeDao.getHikeById(latest.id) != null &&
            sameRouteChunks(latestChunks, currentChunks)
        if (stillMatches) {
            localStateRepairer.upsertElevationMetricsBestEffort(
                hikeId = hikeId.value,
                climbMeters = prepared.stats.elevationGainMeters,
                descentMeters = prepared.stats.elevationLossMeters,
                elevationRouteRevision = prepared.filledElevationRevision
            )
        }
    }

    private fun sameRouteChunks(first: List<HikeRouteChunkEntity>, second: List<HikeRouteChunkEntity>): Boolean =
        first.size == second.size &&
            first.indices.all { index ->
                first[index].chunkIndex == second[index].chunkIndex &&
                    first[index].chunkBlob.contentEquals(second[index].chunkBlob)
            }

    private data class PreparedElevationFill(
        val sourceChunks: List<HikeRouteChunkEntity>,
        val stats: HikeRouteStatistics,
        val filledElevationRevision: String,
        val newChunks: List<HikeRouteChunkEntity>
    )
}
