package app.openhikes.core.data

import android.database.SQLException
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryUnavailableException
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.database.dao.TrailDraftDao
import app.openhikes.core.database.dao.TrailStopRecentDao
import app.openhikes.core.database.entity.TrailDraftEntity
import app.openhikes.core.database.entity.TrailStopRecentEntity
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailStopRecent
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Outcome of reading the device-local Trail Maker draft, distinguishing true absence from a read or
 * decode failure and from a launch running on temporary in-memory storage.
 */
sealed interface TrailDraftLoadResult {
    /** No draft row is stored on this device; any stored row is never reported as this. */
    data object Empty : TrailDraftLoadResult

    /** A stored draft was read and decoded cleanly. */
    data class Loaded(val draft: StoredTrailDraft) : TrailDraftLoadResult

    /** Storage refused to read the stored draft; retrying may succeed. */
    data class ReadFailed(val cause: Throwable) : TrailDraftLoadResult

    /**
     * A stored row exists but could not be decoded, or decoded to nothing this version recognizes;
     * preserved until an explicit decision.
     */
    data class Malformed(val cause: Throwable) : TrailDraftLoadResult

    /**
     * This launch is running on temporary in-memory storage because the library databases could not
     * be opened; any real draft on disk is out of reach and untouched, and nothing written here
     * survives relaunch.
     */
    data object TemporaryStorage : TrailDraftLoadResult
}

/**
 * Device-local repository storing the in-progress Trail Maker draft and recent stop search picks.
 */
interface TrailDraftRepository {
    val recentStops: Flow<List<TrailStopRecent>>

    suspend fun loadDraft(): TrailDraftLoadResult

    /**
     * Writes [draft] (or clears the store when it is empty), failing when storage refuses or this
     * launch is temporary so Keep for Later can stay open instead of losing the drawing.
     */
    suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit>

    /**
     * Clears the stored draft, failing when storage refuses or this launch is temporary so a
     * discard or a finished save never reports success while the drawing would come back the next
     * time Trail Maker opens.
     */
    suspend fun clearDraft(): Result<Unit>

    suspend fun recordRecentStop(recent: TrailStopRecent)

    suspend fun removeRecentStop(id: String)
}

@Singleton
internal class OfflineFirstTrailDraftRepository @Inject constructor(
    private val trailDraftDao: TrailDraftDao,
    private val trailStopRecentDao: TrailStopRecentDao,
    private val libraryStorage: LibraryStorage,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : TrailDraftRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private val draftMutex = Mutex()

    override val recentStops: Flow<List<TrailStopRecent>> = trailStopRecentDao.observeAll().map { entities ->
        entities.map { entity ->
            TrailStopRecent(
                id = entity.id,
                name = entity.name,
                subtitle = entity.subtitle,
                latitude = entity.latitude,
                longitude = entity.longitude
            )
        }
    }

    override suspend fun loadDraft(): TrailDraftLoadResult = draftMutex.withLock {
        withContext(ioDispatcher) {
            if (!libraryStorage.isDurable()) return@withContext TrailDraftLoadResult.TemporaryStorage
            val entity = try {
                trailDraftDao.getDraft()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SQLException) {
                return@withContext TrailDraftLoadResult.ReadFailed(error)
            } catch (error: IOException) {
                return@withContext TrailDraftLoadResult.ReadFailed(error)
            } catch (error: IllegalStateException) {
                return@withContext TrailDraftLoadResult.ReadFailed(error)
            } ?: return@withContext TrailDraftLoadResult.Empty
            decodeDraft(entity.draftJson)
        }
    }

    override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> = draftMutex.withLock {
        withContext(ioDispatcher) {
            if (!libraryStorage.isDurable()) return@withContext Result.failure(LibraryUnavailableException())
            runStorageCatching {
                if (draft.isEmpty) {
                    trailDraftDao.clear()
                } else {
                    trailDraftDao.upsert(
                        TrailDraftEntity(
                            id = TrailDraftEntity.SINGLETON_ID,
                            draftJson = json.encodeToString(StoredTrailDraft.serializer(), draft),
                            updatedAtEpochMillis = clock.nowEpochMillis()
                        )
                    )
                }
            }
        }
    }

    override suspend fun clearDraft(): Result<Unit> = draftMutex.withLock {
        withContext(ioDispatcher) {
            if (!libraryStorage.isDurable()) return@withContext Result.failure(LibraryUnavailableException())
            runStorageCatching { trailDraftDao.clear() }
        }
    }

    override suspend fun recordRecentStop(recent: TrailStopRecent) {
        if (recent.name.isBlank()) return
        withContext(ioDispatcher) {
            if (!libraryStorage.isDurable()) return@withContext
            runStorageCatching {
                val existing = trailStopRecentDao.getAll()
                val duplicateIds = existing
                    .filter { entry ->
                        TrailStopRecent(
                            id = entry.id,
                            name = entry.name,
                            subtitle = entry.subtitle,
                            latitude = entry.latitude,
                            longitude = entry.longitude
                        ).isSamePlaceAs(recent)
                    }
                    .map { it.id }
                if (duplicateIds.isNotEmpty()) {
                    trailStopRecentDao.deleteByIds(duplicateIds)
                }
                trailStopRecentDao.upsert(
                    TrailStopRecentEntity(
                        id = recent.id,
                        name = recent.name,
                        subtitle = recent.subtitle,
                        latitude = recent.latitude,
                        longitude = recent.longitude,
                        usedAtEpochMillis = clock.nowEpochMillis()
                    )
                )
                val allAfter = trailStopRecentDao.getAll()
                if (allAfter.size > TrailStopRecent.LIMIT) {
                    trailStopRecentDao.deleteByIds(allAfter.drop(TrailStopRecent.LIMIT).map { it.id })
                }
            }
        }
    }

    override suspend fun removeRecentStop(id: String) {
        withContext(ioDispatcher) {
            if (!libraryStorage.isDurable()) return@withContext
            runStorageCatching { trailStopRecentDao.deleteById(id) }
        }
    }

    private fun decodeDraft(rawJson: String): TrailDraftLoadResult = try {
        val decoded = json.decodeFromString(StoredTrailDraft.serializer(), rawJson)
        // An empty drawing is cleared, never stored: a row with nothing recognizable in it is
        // something this version cannot read, and must not be mistaken for no drawing at all.
        if (decoded.isEmpty) {
            TrailDraftLoadResult.Malformed(IllegalArgumentException("Stored draft holds no recognized stops or places"))
        } else {
            TrailDraftLoadResult.Loaded(decoded)
        }
    } catch (error: SerializationException) {
        TrailDraftLoadResult.Malformed(error)
    } catch (error: IllegalArgumentException) {
        TrailDraftLoadResult.Malformed(error)
    }

    private suspend fun runStorageCatching(block: suspend () -> Unit): Result<Unit> = try {
        block()
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SQLException) {
        Result.failure(error)
    } catch (error: IOException) {
        Result.failure(error)
    } catch (error: IllegalStateException) {
        Result.failure(error)
    }
}
