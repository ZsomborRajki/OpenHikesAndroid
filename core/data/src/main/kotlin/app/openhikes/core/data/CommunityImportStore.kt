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
import app.openhikes.core.database.entity.PendingCommonsPhotoEntity
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityPhotoCopyResult
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.SharedPhotoAuthor
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Main-safe persistence coordinator importing a community trail (a curated route or a hike another
 * hiker published) and its staged photographs, from Wikimedia Commons or from that hiker, into the
 * local library.
 *
 * Mirrors iOS `CommunityImport` invariants:
 * - Atomic duplicate check by `imported_from_listing_id` before inserting.
 * - Distance recomputed strictly from the imported [route], keeping [CommunityListing.tintHex].
 * - Staged Commons photographs copied into [HikePhotoStore] with full license/author credit and
 *   NEVER mirrored to the system MediaStore library (`saveToSystemLibrary = false`).
 *
 * Unlike iOS, which can only retry while the preview that downloaded the photographs is open,
 * every photograph the hike is owed is recorded as a [PendingCommonsPhotoEntity] in the hike's
 * own insert transaction. A retry works from those rows, keyed by stable Commons id rather than
 * by position in a preview's list, uses this visit's staged copy when it has one, and downloads
 * the rest from Commons again. Each photo row takes an id derived from the hike and the Commons
 * id, and lands in the same transaction that clears its pending row, so neither a second retry
 * nor one racing the first can attach a photograph twice.
 */
@Suppress("LongParameterList")
internal class CommunityImportStore(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val hikePhotoDao: HikePhotoDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val photoStore: HikePhotoStore,
    private val commonsPhotoSource: CommonsPhotoSource,
    private val stagingManager: CommunityStagingManager,
    private val clock: OpenHikesClock,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher
) {
    private val pendingPhotoMutex = Mutex()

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
        val prepared = withContext(defaultDispatcher) { prepareImport(listing, route, commonsPhotos) }
        val commitResult = commitHikeAtomically(listing.id, prepared)
        val (hikeId, alreadyExisted) = commitResult.getOrElse { return@withContext Result.failure(it) }
        if (!alreadyExisted && prepared.elevationRevision != null) {
            localStateRepairer.upsertElevationMetricsBestEffort(
                hikeId = hikeId.value,
                climbMeters = prepared.stats.elevationGainMeters,
                descentMeters = prepared.stats.elevationLossMeters,
                elevationRouteRevision = prepared.elevationRevision
            )
        }
        // Saving an already saved trail again finishes what an earlier save missed, from this
        // visit's downloads only: the import button should not wait on Commons.
        val photoCopy = copyPendingPhotos(
            hikeId = hikeId,
            listingId = listing.id,
            stagedPhotos = commonsPhotos,
            downloadsMissing = false
        )
        Result.success(
            CommunityImportOutcome(
                hikeId = hikeId,
                importedPhotoCount = photoCopy.importedCount,
                missingPhotoCount = photoCopy.missingCount
            )
        )
    }

    /**
     * Copies every photograph [hikeId] is still owed, preferring a staged copy from
     * [stagedPhotos] with the same Commons id and downloading the others again.
     */
    suspend fun retryPhotoImport(
        hikeId: HikeId,
        stagedPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityPhotoCopyResult> = withContext(ioDispatcher) {
        val existingHike = hikeDao.getHikeById(hikeId.value)
            ?: return@withContext Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
        if (existingHike.isRecording) {
            return@withContext Result.failure(IllegalStateException("Cannot attach community photos to a recording"))
        }
        val listingId = existingHike.importedFromListingId
            ?: return@withContext Result.success(CommunityPhotoCopyResult(importedCount = 0))
        Result.success(
            copyPendingPhotos(
                hikeId = hikeId,
                listingId = listingId,
                stagedPhotos = stagedPhotos,
                downloadsMissing = true
            )
        )
    }

    private fun prepareImport(
        listing: CommunityListing,
        route: List<RouteCoordinate>,
        commonsPhotos: List<CommonsTrailPhoto>
    ): PreparedCommunityImport {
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
            pendingPhotos = commonsPhotos.distinctBy(CommonsTrailPhoto::id).map { it.toPendingEntity(hikeId) },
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
                if (prepared.pendingPhotos.isNotEmpty()) {
                    hikePhotoDao.insertPendingCommonsPhotos(prepared.pendingPhotos)
                }
                HikeId(prepared.entity.id) to false
            }
        }
    }

    private suspend fun copyPendingPhotos(
        hikeId: HikeId,
        listingId: String,
        stagedPhotos: List<CommonsTrailPhoto>,
        downloadsMissing: Boolean
    ): CommunityPhotoCopyResult {
        // One settlement at a time, so two retries never download and attach the same photograph.
        return pendingPhotoMutex.withLock {
            val pending = hikePhotoDao.getPendingCommonsPhotos(hikeId.value)
            if (pending.isEmpty()) return@withLock CommunityPhotoCopyResult(importedCount = 0)
            val sources = PendingPhotoSources(stagedPhotos, downloadsMissing)
            var importedCount = 0
            try {
                for (row in pending) {
                    currentCoroutineContext().ensureActive()
                    if (settlePendingPhoto(hikeId, listingId, row, sources)) importedCount += 1
                }
            } finally {
                sources.close()
            }
            CommunityPhotoCopyResult(
                importedCount = importedCount,
                missingCount = hikePhotoDao.countPendingCommonsPhotos(hikeId.value)
            )
        }
    }

    /**
     * Lands one owed photograph, returning `true` when this call attached it. A photo row that is
     * already there under the photograph's stable id only needs its pending row cleared.
     */
    private suspend fun settlePendingPhoto(
        hikeId: HikeId,
        listingId: String,
        row: PendingCommonsPhotoEntity,
        sources: PendingPhotoSources
    ): Boolean {
        val photoId = stablePhotoId(hikeId, row.commonsId)
        if (hikePhotoDao.getById(photoId) != null) {
            hikePhotoDao.deletePendingCommonsPhoto(hikeId.value, row.commonsId)
            return false
        }
        val photo = row.toCommonsTrailPhoto()
        return photo != null && copySinglePhoto(hikeId, listingId, photo, photoId, sources)
    }

    private suspend fun copySinglePhoto(
        hikeId: HikeId,
        listingId: String,
        photo: CommonsTrailPhoto,
        photoId: String,
        sources: PendingPhotoSources
    ): Boolean {
        val payload = sources.payloadFor(photo) ?: return false
        val written = photoStore.writeOriginal(photoId, payload.bytes, payload.extension).isSuccess
        return written && insertStagedPhotoEntity(hikeId, listingId, photo, photoId, payload.extension)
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
            latitude = photo.mapCoordinate?.latitude,
            longitude = photo.mapCoordinate?.longitude,
            assetLocalIdentifier = null,
            matchEvidenceId = null,
            importedFromListingId = listingId,
            importedAuthorName = photo.credit.author,
            sentToCommunityAtEpochMillis = null,
            isPlaceOnly = false,
            placeId = null,
            // A photo another hiker shared is theirs, not a licensed file: its owed row carries an
            // empty license, and the copy keeps none.
            licenseJson = photo.toHikePhotoLicense()
                ?.takeIf { it.name.isNotBlank() || it.sourceUrl.isNotBlank() }
                ?.let { Json.encodeToString(it) }
        )
        // The photo is attached only while it is still owed: one settled or removed meanwhile is not
        // attached again, and only an attach this call made is counted.
        val attached = runCatching {
            database.withTransaction {
                val stillOwed = hikePhotoDao.deletePendingCommonsPhoto(hikeId.value, photo.id) > 0
                if (stillOwed) hikePhotoDao.insert(entity)
                stillOwed
            }
        }.getOrDefault(false)
        if (!attached && hikePhotoDao.getById(photoId) == null) {
            photoStore.deleteFiles(
                HikePhoto(
                    id = photoId,
                    hikeId = hikeId,
                    capturedAtEpochMillis = entity.capturedAtEpochMillis,
                    pathExtension = extension
                )
            )
        }
        return attached
    }

    /**
     * Where an owed photograph's bytes come from: this visit's staged copy when it has a readable
     * one, otherwise, when [downloadsMissing], a fresh download into a throwaway staging directory.
     */
    private inner class PendingPhotoSources(
        stagedPhotos: List<CommonsTrailPhoto>,
        private val downloadsMissing: Boolean
    ) {
        private val stagedById = stagedPhotos.associateBy(CommonsTrailPhoto::id)
        private var downloadDirectory: File? = null

        suspend fun payloadFor(photo: CommonsTrailPhoto): StagedPhotoPayload? =
            readStagedPhoto(stagedById[photo.id]?.localFilePath) ?: if (downloadsMissing) download(photo) else null

        private suspend fun download(photo: CommonsTrailPhoto): StagedPhotoPayload? {
            val directory = downloadDirectory
                ?: stagingManager.createVisitDirectory(REPAIR_STAGING_PREFIX).also { downloadDirectory = it }
            val downloaded = commonsPhotoSource.downloadPhoto(photo, directory.absolutePath)
            return readStagedPhoto(downloaded?.localFilePath)
        }

        suspend fun close() {
            val directory = downloadDirectory ?: return
            withContext(NonCancellable) { stagingManager.deleteDirectory(directory) }
        }
    }

    private class StagedPhotoPayload(val bytes: ByteArray, val extension: String)

    private data class PreparedCommunityImport(
        val entity: HikeEntity,
        val chunks: List<HikeRouteChunkEntity>,
        val pendingPhotos: List<PendingCommonsPhotoEntity>,
        val stats: HikeRouteStatistics,
        val elevationRevision: String?
    )

    private companion object {
        const val MINIMUM_ROUTE_POINTS = 2
        const val REPAIR_STAGING_PREFIX = "repair"

        /** The same photograph on the same hike always gets the same photo id. */
        fun stablePhotoId(hikeId: HikeId, commonsId: String): String =
            UUID.nameUUIDFromBytes("${hikeId.value}/$commonsId".toByteArray(Charsets.UTF_8)).toString()

        /**
         * Where an owed shared photo whose spot did not come with it is "taken": off the globe, so it
         * lands without one. Not NaN, which SQLite stores as NULL, and the owed row is then dropped.
         */
        const val NO_SPOT = 999.0

        fun CommonsTrailPhoto.toPendingEntity(hikeId: String): PendingCommonsPhotoEntity = PendingCommonsPhotoEntity(
            hikeId = hikeId,
            commonsId = id,
            pageId = pageId,
            latitude = mapCoordinate?.latitude ?: NO_SPOT,
            longitude = mapCoordinate?.longitude ?: NO_SPOT,
            capturedAtEpochMillis = capturedAtEpochMillis,
            thumbnailUrl = thumbnailUrl,
            creditJson = Json.encodeToString(credit),
            distanceAlongRouteMeters = distanceAlongRouteMeters
        )

        fun PendingCommonsPhotoEntity.toCommonsTrailPhoto(): CommonsTrailPhoto? = runCatching {
            val credit = Json.decodeFromString<CommonsPhotoCredit>(creditJson)
            val hasSpot = latitude in -90.0..90.0 && longitude in -180.0..180.0
            CommonsTrailPhoto(
                id = commonsId,
                pageId = pageId,
                coordinate = if (hasSpot) GeoCoordinate(latitude, longitude) else GeoCoordinate(0.0, 0.0),
                capturedAtEpochMillis = capturedAtEpochMillis,
                thumbnailUrl = thumbnailUrl,
                credit = credit,
                distanceAlongRouteMeters = distanceAlongRouteMeters,
                sharedBy = if (hasSpot) {
                    null
                } else {
                    SharedPhotoAuthor(
                        authorId = "",
                        name = credit.author.orEmpty(),
                        listingId = "",
                        hasLocation = false
                    )
                }
            )
        }.getOrNull()
    }
}
