package app.openhikes.core.data

import android.database.SQLException
import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikeRawRouteChunkEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Manages live recording drafts (`isRecording = true`), positive local draft ownership, atomic
 * finalization into a saved [Hike] + [HikeWalkEntity], and safe orphan cleanup.
 */
@Suppress("LongParameterList")
internal class RecordingDraftStore(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikePhotoDao: HikePhotoDao,
    private val hikeWalkDao: HikeWalkDao,
    private val hikeLocalStateDao: HikeLocalStateDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val photoStore: HikePhotoStore,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val routeCommits: TrailRouteCommits = TrailRouteCommits()
) {
    private class RecordingWrite(val saved: FinalizedRecording, val inserted: Boolean)

    // Only one session can await Retry Save. Keep its header, never its trace or photos. Accessed
    // under the route writer so even a retry already encoding when Stop commits sees the receipt.
    private var lastCommit: FinalizedRecording? = null

    suspend fun createOrClaimRecordingDraft(hikeId: HikeId, startedAtEpochMillis: Long, title: String): Result<Hike> =
        withContext(ioDispatcher) {
            runStorageCatching {
                val existing = hikeDao.getHikeById(hikeId.value)
                if (existing != null) {
                    if (existing.isRecording) {
                        claimLocalDraft(hikeId.value)
                    }
                    val chunks = hikeDao.getRouteChunks(hikeId.value)
                    val trailPoints = trailPointDao.getByHikeId(hikeId.value)
                    val photos = hikePhotoDao.getByHikeId(hikeId.value)
                    return@runStorageCatching Result.success(existing.toDomain(chunks, trailPoints, photos))
                }

                val tintIndex = hikeDao.getHikeCount()
                val boundedTitle = RecordedHike.boundedTitle(title)
                val entity = HikeEntity(
                    id = hikeId.value,
                    title = boundedTitle,
                    customName = null,
                    distanceMeters = 0.0,
                    durationSeconds = null,
                    dateEpochMillis = startedAtEpochMillis,
                    tintHex = RouteTint.forIndex(tintIndex),
                    routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
                    routeLinePatternId = RouteLinePattern.Default.id,
                    routeBorderHex = RouteBorder.NONE_HEX,
                    isRecording = true,
                    autoFollowEnabled = true,
                    trackDescription = null,
                    author = null,
                    keywords = null,
                    routePointCount = 0,
                    rawRoutePointCount = 0
                )
                // Claimed first: a draft this device does not own is one no sweep ever deletes.
                claimLocalDraft(hikeId.value)
                try {
                    database.withTransaction {
                        hikeDao.insertHike(entity)
                    }
                } catch (refused: SQLException) {
                    localStateRepairer.deleteBestEffort(hikeId.value)
                    throw refused
                }
                Result.success(entity.toDomain(emptyList(), emptyList()))
            }
        }

    suspend fun finalizeRecordingDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording,
        beforeCommit: (suspend () -> Unit)? = null
    ): Result<FinalizedRecording> = withContext(ioDispatcher) {
        if (shouldFailFirstSave()) {
            return@withContext Result.failure(IOException("Simulated save failure"))
        }

        runStorageCatching {
            val (chunks, rawChunks) = withContext(defaultDispatcher) {
                encodeFinalizedChunks(hikeId.value, prepared)
            }
            val walk = buildRecordedWalkEntity(hikeId.value, startedAtEpochMillis, endedAtEpochMillis, prepared)
            val write = routeCommits.writeRecording<RecordingWrite>(
                hikeId,
                route = { if (it.inserted) prepared.route else null }
            ) { generation ->
                val prior = lastCommit?.takeIf {
                    it.hike.id == hikeId && it.hike.dateEpochMillis == startedAtEpochMillis
                }

                // Health Connect files in a different database. Admit it under the same writer
                // as deletion and restore, without nesting Room transactions across databases.
                if (prior == null && beforeCommit != null && hikeDao.getHikeById(hikeId.value)?.isRecording != false) {
                    beforeCommit()
                }

                // A missing draft is legitimate on recovery from temporary storage. Decide only
                // here: a restore may have filled the slot during encoding or while we waited.
                val result = database.withTransaction {
                    val existing = hikeDao.getHikeById(hikeId.value)
                    if (prior != null && (prior.generation != generation || existing?.isRecording != false)) {
                        return@withTransaction RecordingWrite(prior, inserted = false)
                    }
                    val points = trailPointDao.getByHikeId(hikeId.value)
                    val photos = hikePhotoDao.getByHikeId(hikeId.value)
                    if (existing != null && !existing.isRecording) {
                        val saved = existing.toDomain(emptyList(), points, photos)
                        val original = FinalizedRecording(saved, prior?.generation)
                        return@withTransaction RecordingWrite(original, inserted = false)
                    }
                    val entity =
                        buildFinalizedEntity(hikeId, title, customName, startedAtEpochMillis, prepared, existing)
                    hikeDao.replaceHikeWithRoute(entity, chunks)
                    hikeDao.replaceRawRouteChunks(hikeId.value, rawChunks)
                    hikeWalkDao.insert(walk)
                    val saved = entity.toDomainWithRoute(prepared.route, points, photos)
                    RecordingWrite(FinalizedRecording(saved, generation), inserted = true)
                }
                if (result.inserted) rememberCommit(result.saved, prepared)
                result
            }
            Result.success(write.saved)
        }
    }

    private suspend fun rememberCommit(saved: FinalizedRecording, prepared: PreparedRecording) {
        val header = saved.hike.copy(route = emptyList(), places = emptyList(), photos = emptyList(), routeEdit = null)
        lastCommit = FinalizedRecording(header, saved.generation)
        // The local read is as optional as the write. Finish both before a queued delete or
        // restore can reuse the ID, so the new row never receives this session's elevation.
        runStorageCatching {
            upsertFinalizedLocalState(header.id.value, prepared)
            Result.success(Unit)
        }
    }

    /**
     * Keeps a walk recorded on a paired watch as [hikeId], built as [finalizeRecordingDraft] builds
     * a phone recording (the hike, its route, and its recorded walk), but only when the library has
     * no hike or receipt under [hikeId]. The check and the writes share one transaction, so two
     * deliveries racing each other still write it once. Returns `null` for a repeat delivery.
     */
    suspend fun saveWatchWalk(
        hikeId: HikeId,
        title: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<Hike?> = withContext(ioDispatcher) {
        runStorageCatching {
            if (hikeDao.hasStoredWatchWalk(hikeId.value)) return@runStorageCatching Result.success(null)
            val entity = buildFinalizedEntity(hikeId, title, null, startedAtEpochMillis, prepared, existing = null)
            val (chunks, rawChunks) = withContext(defaultDispatcher) {
                encodeFinalizedChunks(hikeId.value, prepared)
            }
            val walk = buildRecordedWalkEntity(hikeId.value, startedAtEpochMillis, endedAtEpochMillis, prepared)
            val written = routeCommits.insertRoute(database, hikeId, prepared.route) {
                if (hikeDao.hasStoredWatchWalk(hikeId.value)) {
                    false
                } else {
                    hikeDao.replaceHikeWithRoute(entity, chunks)
                    hikeDao.replaceRawRouteChunks(hikeId.value, rawChunks)
                    hikeWalkDao.insert(walk)
                    hikeDao.recordWatchWalk(hikeId.value)
                    true
                }
            }
            if (!written) return@runStorageCatching Result.success(null)
            upsertFinalizedLocalState(hikeId.value, prepared)
            val points = trailPointDao.getByHikeId(hikeId.value)
            Result.success(entity.toDomain(chunks, points, emptyList()))
        }
    }

    private fun encodeFinalizedChunks(
        hikeId: String,
        prepared: PreparedRecording
    ): Pair<List<HikeRouteChunkEntity>, List<HikeRawRouteChunkEntity>> {
        val encodedRoute = RouteBlobCodec.encodeChunked(prepared.route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = hikeId, chunkIndex = index, chunkBlob = blob)
        }
        val encodedRaw = if (prepared.rawRoute.isNotEmpty()) {
            RouteBlobCodec.encodeChunked(prepared.rawRoute).mapIndexed { index, blob ->
                HikeRawRouteChunkEntity(hikeId = hikeId, chunkIndex = index, chunkBlob = blob)
            }
        } else {
            emptyList()
        }
        return encodedRoute to encodedRaw
    }

    private fun buildRecordedWalkEntity(
        hikeId: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): HikeWalkEntity {
        val routeRevision = TrailWalkRecord.routeRevision(prepared.route)
        val walkAxisMeters = if (prepared.routeLengthMeters > 0.0) {
            prepared.routeLengthMeters
        } else {
            prepared.distanceMeters
        }
        val coveredIntervals = if (walkAxisMeters > 0.0) {
            Json.encodeToString(listOf(0.0, walkAxisMeters))
        } else {
            "[]"
        }
        return HikeWalkEntity(
            id = UUID.randomUUID().toString(),
            hikeId = hikeId,
            startedAtEpochMillis = startedAtEpochMillis,
            endedAtEpochMillis = maxOf(startedAtEpochMillis, endedAtEpochMillis),
            distanceMeters = prepared.distanceMeters,
            durationSeconds = prepared.recordedSeconds,
            coveredIntervalsJson = coveredIntervals,
            furthestDistanceMeters = walkAxisMeters,
            routeDistanceMeters = walkAxisMeters,
            endReasonId = TrailWalkEndReason.RECORDED.storedId,
            routeRevision = routeRevision
        )
    }

    private suspend fun buildFinalizedEntity(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        prepared: PreparedRecording,
        existing: HikeEntity?
    ): HikeEntity {
        val boundedTitle = RecordedHike.boundedTitle(title)
        val boundedCustomName = RecordedHike.boundedCustomName(customName)
        val tintHex = existing?.tintHex ?: RouteTint.forIndex(hikeDao.getHikeCount())
        val initialEdit = RouteEdit(
            assembly = prepared.assembly,
            notOnFoot = prepared.notOnFoot
        )
        return HikeEntity(
            id = hikeId.value,
            title = boundedTitle,
            customName = boundedCustomName,
            distanceMeters = prepared.distanceMeters,
            durationSeconds = prepared.recordedSeconds,
            dateEpochMillis = startedAtEpochMillis,
            tintHex = tintHex,
            routeWidthDp = existing?.routeWidthDp ?: HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            routeLinePatternId = existing?.routeLinePatternId ?: RouteLinePattern.Default.id,
            routeBorderHex = existing?.routeBorderHex ?: RouteBorder.NONE_HEX,
            isRecording = false,
            autoFollowEnabled = existing?.autoFollowEnabled ?: true,
            trackDescription = existing?.trackDescription,
            author = existing?.author,
            keywords = existing?.keywords,
            routePointCount = prepared.route.size,
            routeEditJson = encodeRouteEdit(initialEdit),
            rawRoutePointCount = prepared.rawRoute.size
        )
    }

    private suspend fun upsertFinalizedLocalState(hikeId: String, prepared: PreparedRecording) {
        val currentLocal = hikeLocalStateDao.getByHikeId(hikeId)
        localStateRepairer.upsertBestEffort(
            HikeLocalStateEntity(
                hikeId = hikeId,
                listOrder = currentLocal?.listOrder,
                climbMeters = prepared.elevationGainMeters,
                descentMeters = prepared.elevationLossMeters,
                elevationRouteRevision = RouteElevationRevision.of(prepared.route),
                ownsRecordingDraft = false,
                autoSavedTileKeysJson = currentLocal?.autoSavedTileKeysJson ?: "[]",
                walkInProgressJson = currentLocal?.walkInProgressJson
            )
        )
    }

    suspend fun deleteRecordingDraft(hikeId: HikeId): Result<Unit> = withContext(ioDispatcher) {
        runStorageCatching {
            val existing = hikeDao.getHikeById(hikeId.value)
            if (existing == null) {
                localStateRepairer.deleteBestEffort(hikeId.value)
                return@runStorageCatching Result.success(Unit)
            }
            if (!existing.isRecording) {
                return@runStorageCatching Result.success(Unit)
            }
            val photos = hikePhotoDao.getByHikeId(hikeId.value).map { it.toDomain() }
            hikeDao.deleteHikeById(hikeId.value)
            localStateRepairer.deleteBestEffort(hikeId.value)
            photoStore.deleteFiles(photos)
            Result.success(Unit)
        }
    }

    suspend fun deleteOwnedOrphanedRecordingDrafts(exceptHikeId: HikeId?): Result<Int> = withContext(ioDispatcher) {
        runStorageCatching {
            val ownedDraftIds = hikeLocalStateDao.getOwnedRecordingDraftIds().toSet()
            val recordingIds = hikeDao.getRecordingHikeIds()
            var deletedCount = 0
            for (draftId in recordingIds) {
                if (draftId != exceptHikeId?.value && ownedDraftIds.contains(draftId)) {
                    val photos = hikePhotoDao.getByHikeId(draftId).map { it.toDomain() }
                    if (hikeDao.deleteHikeById(draftId) > 0) {
                        deletedCount += 1
                        photoStore.deleteFiles(photos)
                    }
                    localStateRepairer.deleteBestEffort(draftId)
                }
            }
            // A start claims its draft before adding it, so a refused one can leave a claim to nothing.
            for (claimedId in ownedDraftIds - recordingIds.toSet()) {
                if (claimedId != exceptHikeId?.value && hikeDao.getHikeById(claimedId) == null) {
                    localStateRepairer.deleteBestEffort(claimedId)
                }
            }
            Result.success(deletedCount)
        }
    }

    private suspend fun <T> runStorageCatching(block: suspend () -> Result<T>): Result<T> = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SQLException) {
        Result.failure(error)
    } catch (error: IOException) {
        Result.failure(error)
    } catch (error: IllegalStateException) {
        Result.failure(error)
    }

    /**
     * Notes that this device owns the draft. One it owns already takes no write, which a phone with no
     * storage left would refuse: an interrupted recording then comes back there as it does anywhere.
     */
    private suspend fun claimLocalDraft(hikeId: String) {
        val existing = hikeLocalStateDao.getByHikeId(hikeId)
        if (existing?.ownsRecordingDraft == true) return
        val updated = existing?.copy(ownsRecordingDraft = true) ?: HikeLocalStateEntity(
            hikeId = hikeId,
            listOrder = null,
            climbMeters = null,
            descentMeters = null,
            elevationRouteRevision = null,
            ownsRecordingDraft = true,
            autoSavedTileKeysJson = "[]"
        )
        hikeLocalStateDao.upsert(updated)
    }
}
