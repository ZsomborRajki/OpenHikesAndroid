package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityPhotoCopyResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Main-safe persistence coordinator importing a curated community trail and its staged Wikimedia
 * Commons photographs into the local library.
 *
 * Mirrors iOS `CommunityImport` invariants:
 * - Atomic duplicate check by `imported_from_listing_id` before inserting.
 * - Distance recomputed strictly from the imported [route], keeping [CommunityListing.tintHex].
 * - Staged Commons photographs copied into [HikePhotoStore] with full license/author credit and
 *   NEVER mirrored to the system MediaStore library (`saveToSystemLibrary = false`).
 */
@Suppress("LongParameterList")
internal class CommunityImportStore(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val hikePhotoDao: HikePhotoDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val photoStore: HikePhotoStore,
    private val clock: OpenHikesClock,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher
) {
    suspend fun importTrail(
        listing: CommunityListing,
        route: List<RouteCoordinate>,
        commonsPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityImportOutcome> = withContext(ioDispatcher) {
        if (route.size < MINIMUM_ROUTE_POINTS) {
            return@withContext Result.failure(IllegalArgumentException("Route has fewer than two points"))
        }
        if (shouldFailFirstSave()) {
            return@withContext Result.failure(IOException("Simulated community import failure"))
        }
        val prepared = withContext(defaultDispatcher) { prepareImport(listing, route) }
        val commitResult = commitHikeAtomically(listing.id, prepared)
        val (hikeId, alreadyExisted) = commitResult.getOrElse { return@withContext Result.failure(it) }
        if (alreadyExisted) {
            return@withContext Result.success(CommunityImportOutcome(hikeId = hikeId, importedPhotoCount = 0))
        }
        if (prepared.elevationRevision != null) {
            localStateRepairer.upsertElevationMetricsBestEffort(
                hikeId = hikeId.value,
                climbMeters = prepared.stats.elevationGainMeters,
                descentMeters = prepared.stats.elevationLossMeters,
                elevationRouteRevision = prepared.elevationRevision
            )
        }
        val photoCopy = copyCommonsPhotos(
            hikeId = hikeId,
            listingId = listing.id,
            photos = commonsPhotos,
            indices = commonsPhotos.indices.toList()
        )
        Result.success(
            CommunityImportOutcome(
                hikeId = hikeId,
                importedPhotoCount = photoCopy.importedCount,
                failedPhotoIndices = photoCopy.failedIndices
            )
        )
    }

    suspend fun retryPhotoImport(
        hikeId: HikeId,
        listingId: String,
        commonsPhotos: List<CommonsTrailPhoto>,
        failedIndices: List<Int>
    ): Result<CommunityPhotoCopyResult> = withContext(ioDispatcher) {
        val existingHike = hikeDao.getHikeById(hikeId.value)
            ?: return@withContext Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
        if (existingHike.isRecording) {
            return@withContext Result.failure(IllegalStateException("Cannot attach community photos to a recording"))
        }
        val result = copyCommonsPhotos(
            hikeId = hikeId,
            listingId = listingId,
            photos = commonsPhotos,
            indices = failedIndices.filter { it in commonsPhotos.indices }.distinct()
        )
        Result.success(result)
    }

    private fun prepareImport(listing: CommunityListing, route: List<RouteCoordinate>): PreparedCommunityImport {
        val hikeId = UUID.randomUUID().toString()
        val distanceMeters = RouteGeometry.routeLengthMeters(route)
        val stats = HikeRouteStatistics.from(distanceMeters, route)
        val hasElevation = route.any { it.elevationMeters?.isFinite() == true }
        val elevationRevision = if (hasElevation) RouteElevationRevision.of(route) else null
        val chunks = RouteBlobCodec.encodeChunked(route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = hikeId, chunkIndex = index, chunkBlob = blob)
        }
        val entity = HikeEntity(
            id = hikeId,
            title = listing.title,
            customName = null,
            distanceMeters = distanceMeters,
            durationSeconds = null,
            dateEpochMillis = clock.nowEpochMillis(),
            tintHex = listing.tintHex,
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            routeLinePatternId = RouteLinePattern.Default.id,
            routeBorderHex = RouteBorder.NONE_HEX,
            isRecording = false,
            autoFollowEnabled = false,
            trackDescription = listing.notes,
            author = null,
            keywords = null,
            routePointCount = route.size,
            importedFromListingId = listing.id
        )
        return PreparedCommunityImport(
            entity = entity,
            chunks = chunks,
            stats = stats,
            elevationRevision = elevationRevision
        )
    }

    private suspend fun commitHikeAtomically(
        listingId: String,
        prepared: PreparedCommunityImport
    ): Result<Pair<HikeId, Boolean>> = runCatching {
        database.withTransaction {
            val existing = hikeDao.getHikeByImportedListingId(listingId)
            if (existing != null) {
                HikeId(existing.id) to true
            } else {
                hikeDao.insertHikeWithRoute(prepared.entity, prepared.chunks)
                HikeId(prepared.entity.id) to false
            }
        }
    }

    private suspend fun copyCommonsPhotos(
        hikeId: HikeId,
        listingId: String,
        photos: List<CommonsTrailPhoto>,
        indices: List<Int>
    ): CommunityPhotoCopyResult {
        var importedCount = 0
        val failed = ArrayList<Int>()
        for (index in indices) {
            val photo = photos.getOrNull(index) ?: continue
            val copied = copySingleCommonsPhoto(hikeId, listingId, photo)
            if (copied) importedCount += 1 else failed.add(index)
        }
        return CommunityPhotoCopyResult(importedCount = importedCount, failedIndices = failed)
    }

    private suspend fun copySingleCommonsPhoto(hikeId: HikeId, listingId: String, photo: CommonsTrailPhoto): Boolean {
        val stagedPayload = readStagedPhoto(photo.localFilePath) ?: return false
        val photoId = UUID.randomUUID().toString()
        val written = photoStore.writeOriginal(photoId, stagedPayload.bytes, stagedPayload.extension).isSuccess
        return written && insertStagedPhotoEntity(hikeId, listingId, photo, photoId, stagedPayload.extension)
    }

    private fun readStagedPhoto(localPath: String?): StagedPhotoPayload? {
        val file = localPath?.let(::File)?.takeIf { it.isFile }
        val bytes = file?.let { runCatching { it.readBytes() }.getOrNull() }
        val extension = bytes?.let(ImageDataFormat::detectExtension)
        return if (bytes != null && extension != null) StagedPhotoPayload(bytes, extension) else null
    }

    private suspend fun insertStagedPhotoEntity(
        hikeId: HikeId,
        listingId: String,
        photo: CommonsTrailPhoto,
        photoId: String,
        extension: String
    ): Boolean {
        val entity = HikePhotoEntity(
            id = photoId,
            hikeId = hikeId.value,
            capturedAtEpochMillis = photo.capturedAtEpochMillis.takeIf { it > 0L } ?: clock.nowEpochMillis(),
            pathExtension = extension,
            latitude = photo.coordinate.latitude,
            longitude = photo.coordinate.longitude,
            assetLocalIdentifier = null,
            matchEvidenceId = null,
            importedFromListingId = listingId,
            importedAuthorName = photo.credit.author,
            sentToCommunityAtEpochMillis = null,
            isPlaceOnly = false,
            placeId = null,
            licenseJson = Json.encodeToString(photo.toHikePhotoLicense())
        )
        return runCatching {
            hikePhotoDao.insert(entity)
            true
        }.getOrElse {
            photoStore.deleteFiles(
                HikePhoto(
                    id = photoId,
                    hikeId = hikeId,
                    capturedAtEpochMillis = entity.capturedAtEpochMillis,
                    pathExtension = extension
                )
            )
            false
        }
    }

    private class StagedPhotoPayload(val bytes: ByteArray, val extension: String)

    private data class PreparedCommunityImport(
        val entity: HikeEntity,
        val chunks: List<HikeRouteChunkEntity>,
        val stats: HikeRouteStatistics,
        val elevationRevision: String?
    )

    private companion object {
        const val MINIMUM_ROUTE_POINTS = 2
    }
}
