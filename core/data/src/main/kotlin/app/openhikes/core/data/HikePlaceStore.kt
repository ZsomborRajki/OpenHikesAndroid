package app.openhikes.core.data

import android.database.SQLException
import androidx.room.withTransaction
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryUnavailableException
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceHolding
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Main-safe persistence helper for adding, editing, and removing places on a hike.
 * Enforces iOS OpenHikes invariants: duplicate OSM elements are skipped, OSM places are never
 * renamed or re-categorized, removing a place unfiles its photos back to the hike gallery,
 * and text inputs are grapheme-cluster bounded.
 */
@Suppress("LongParameterList")
internal class HikePlaceStore(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikePhotoDao: HikePhotoDao,
    private val clock: OpenHikesClock,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val recordingJournal: RecordingDraftPlacesJournal,
    private val libraryStorage: LibraryStorage
) {
    private val placeWriteMutex = Mutex()

    suspend fun addPlace(hikeId: HikeId, place: TrailPoint): Result<Boolean> = writePlace(hikeId) {
        if (shouldFailFirstSave()) {
            return@writePlace Result.failure(IOException("Simulated place save failure"))
        }
        if (hikeDao.getHikeById(hikeId.value) == null) {
            return@writePlace Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
        }
        val existing = trailPointDao.getByHikeId(hikeId.value).map { it.toDomain() }
        if (TrailPlaceHolding.isSameElement(place, existing)) {
            return@writePlace Result.success(false)
        }
        val nextSortOrder = trailPointDao.maxSortOrderForHike(hikeId.value) + 1
        val osm = place.osm
        val scopedId = when {
            osm != null -> "${hikeId.value}:osm-${osm.elementType}-${osm.elementId}"
            place.id.isBlank() -> UUID.randomUUID().toString()
            trailPointDao.getById(place.id)?.let { it.hikeId != hikeId.value } == true -> UUID.randomUUID().toString()
            else -> place.id
        }
        val normalized = place.copy(
            id = scopedId,
            hikeId = hikeId,
            name = BoundedText.boundedOrEmpty(place.name, TextBound.TITLE),
            note = BoundedText.boundedOrEmpty(place.note, TextBound.NOTES),
            createdAtEpochMillis = place.createdAtEpochMillis.takeIf { it > 0L } ?: clock.now().toEpochMilli()
        )
        trailPointDao.insert(normalized.toEntity(hikeIdValue = hikeId.value, sortOrder = nextSortOrder))
        Result.success(true)
    }

    suspend fun editPlace(
        hikeId: HikeId,
        placeId: String,
        name: String,
        symbol: TrailPlaceSymbol?,
        note: String,
        coordinate: GeoCoordinate?
    ): Result<Boolean> = writePlace(hikeId) {
        if (shouldFailFirstSave()) {
            return@writePlace Result.failure(IOException("Simulated place edit failure"))
        }
        writePlaceEdit(hikeId, placeId, name, symbol, note, coordinate)
    }

    /** `success(false)` when the place is gone, not the hiker's own, or no row changed. */
    private suspend fun writePlaceEdit(
        hikeId: HikeId,
        placeId: String,
        name: String,
        symbol: TrailPlaceSymbol?,
        note: String,
        coordinate: GeoCoordinate?
    ): Result<Boolean> {
        val entity = trailPointDao.getById(placeId)
        val domain = entity?.takeIf { it.hikeId == hikeId.value }?.toDomain()
        if (domain == null || !domain.isHikersOwn) {
            return Result.success(false)
        }
        val boundedName = BoundedText.boundedOrEmpty(name, TextBound.TITLE)
        val boundedNote = BoundedText.boundedOrEmpty(note, TextBound.NOTES)
        val updated = if (coordinate == null) {
            trailPointDao.updateDetails(id = placeId, name = boundedName, symbol = symbol?.rawValue, note = boundedNote)
        } else {
            trailPointDao.updateDetailsAndPlacement(
                id = placeId,
                name = boundedName,
                symbol = symbol?.rawValue,
                note = boundedNote,
                latitude = coordinate.latitude,
                longitude = coordinate.longitude
            )
        }
        return Result.success(updated > 0)
    }

    suspend fun removePlace(hikeId: HikeId, placeId: String): Result<Unit> = writePlace(hikeId) {
        if (shouldFailFirstSave()) {
            return@writePlace Result.failure(IOException("Simulated place removal failure"))
        }
        database.withTransaction {
            hikePhotoDao.unfileFromPlace(hikeId = hikeId.value, placeId = placeId)
            trailPointDao.deleteById(hikeId = hikeId.value, id = placeId)
        }
        Result.success(Unit)
    }

    /** Place edits share a lock so a concurrent edit cannot publish an earlier set of a recording’s places. */
    private suspend fun <T> writePlace(hikeId: HikeId, write: suspend () -> Result<T>): Result<T> =
        withContext(ioDispatcher) {
            storageResult {
                if (!libraryStorage.isDurable()) return@storageResult Result.failure(LibraryUnavailableException())
                placeWriteMutex.withLock {
                    val draft = hikeDao.getHikeById(hikeId.value)?.isRecording == true
                    if (!draft) return@withLock write()
                    withContext(NonCancellable) { writeDraftPlace(hikeId, write) }
                }
            }
        }

    /**
     * Invalidate the recording’s snapshot before editing the library, then write the places the
     * library holds, whether it took the edit or refused it. A crash or failed refresh leaves them
     * unavailable for sharing, never stale. Never cancelled between the two: a hiker leaving the
     * screen mid-write must not cost the recording its snapshot.
     */
    private suspend fun <T> writeDraftPlace(hikeId: HikeId, write: suspend () -> Result<T>): Result<T> {
        val refresh = recordingJournal.replace(hikeId, null).getOrElse { error -> return Result.failure(error) }
        val result = storageResult { write() }
        if (refresh) refreshJournal(hikeId)
        return result
    }

    private suspend fun refreshJournal(hikeId: HikeId) {
        val waypoints = storageResult {
            val places = trailPointDao.getByHikeId(hikeId.value).map { entity ->
                val place = entity.toDomain()
                GpxWaypoint(
                    coordinate = place.coordinate,
                    elevationMeters = place.elevationMeters?.takeIf(Double::isFinite),
                    name = place.name,
                    symbol = place.symbol,
                    note = place.note,
                    osm = place.osm?.copy(facts = emptyList(), wikidata = null)
                )
            }
            Result.success(places)
        }.getOrNull() ?: return // The library edit succeeded. Places remain unavailable for sharing.
        recordingJournal.replace(hikeId, waypoints)
    }

    private suspend fun <T> storageResult(block: suspend () -> Result<T>): Result<T> = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SQLException) {
        Result.failure(error)
    } catch (error: IllegalStateException) {
        Result.failure(error)
    }
}
