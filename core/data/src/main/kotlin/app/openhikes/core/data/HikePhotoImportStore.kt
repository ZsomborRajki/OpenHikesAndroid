package app.openhikes.core.data

import android.database.SQLException
import android.graphics.ImageDecoder
import androidx.room.withTransaction
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikePhotoArchiveBuilder
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.common.photos.PhotoCreditWording
import app.openhikes.core.common.photos.PreparedHikeArchive
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.ExportedHikeArchive
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PickedPhotoPlacement
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Main-safe persistence coordinator for attaching, deduplicating, mirroring, sharing, removing,
 * and sweeping hike photographs while keeping Room metadata and local disk files consistent, and
 * for writing a hike's GPX file or photo archive for Android's share sheet.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class HikePhotoImportStore(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    hikeWalkDao: HikeWalkDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    photoLibraryMirror: PhotoLibraryMirror,
    private val photoFileIo: PhotoFileIo,
    private val cameraCaptureTempStore: CameraCaptureTempStore,
    private val clock: OpenHikesClock,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val shareCache: ShareCache,
    private val creditWording: PhotoCreditWording,
    private val archiveStagingDir: () -> File,
    private val archiveLimits: () -> HikeArchiveLimits = { HikeArchiveLimits() },
    private val canOpen: (ByteArray) -> Boolean = PhotoBitmapDecoder::canOpen,
    buildSearchPlan: (List<RouteCoordinate>, List<HikeWalk>) -> HikePhotoSearchPlan = { route, walks ->
        HikePhotoSearchPlan.build(route = route, walks = walks, profileRoute = true)
    }
) {
    private val shareFiles = shareCache.hikes
    private val searchPlanLoader = HikePhotoSearchPlanLoader(
        database = database,
        hikeDao = hikeDao,
        hikeWalkDao = hikeWalkDao,
        defaultDispatcher = defaultDispatcher,
        buildSearchPlan = buildSearchPlan
    )
    private val rowWriter = PlacedPhotoRowWriter(hikeDao, hikePhotoDao, photoStore, searchPlanLoader)
    private val mirroredCameraPhotoLinker = MirroredCameraPhotoLinker(
        database = database,
        trailPointDao = trailPointDao,
        hikePhotoDao = hikePhotoDao,
        photoStore = photoStore,
        photoLibraryMirror = photoLibraryMirror
    )
    private val archiveStagingLock = Mutex()

    suspend fun addCameraPhoto(
        hikeId: HikeId,
        rawBytes: ByteArray,
        capturedAtEpochMillis: Long?,
        coordinate: GeoCoordinate?,
        placeId: String?,
        saveToSystemLibrary: Boolean
    ): Result<HikePhoto> = withContext(ioDispatcher) {
        if (shouldFailFirstSave()) {
            Result.failure(IOException("Simulated photo save failure"))
        } else {
            val committed = runPhotoCatching {
                val resolvedTime = resolveCameraCaptureTimestamp(rawBytes, capturedAtEpochMillis)
                val photoId = UUID.randomUUID().toString()
                val writeResult = photoStore.writeCameraJpeg(photoId, rawBytes)
                val writtenFile = writeResult.getOrNull()
                if (writtenFile == null) {
                    Result.failure(writeResult.exceptionOrNull() ?: IOException("Unable to store photo"))
                } else {
                    commitCameraPhotoRow(
                        hikeId = hikeId,
                        photoId = photoId,
                        capturedAtEpochMillis = resolvedTime,
                        coordinate = coordinate,
                        placeId = placeId,
                        writtenFile = writtenFile
                    ).map { saved -> saved to writtenFile }
                }
            }
            committed.map { (saved, writtenFile) ->
                if (saveToSystemLibrary) {
                    mirroredCameraPhotoLinker.mirrorAndLinkBestEffort(saved, writtenFile) ?: saved
                } else {
                    saved
                }
            }
        }
    }

    suspend fun addPickedPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        assetLocalIdentifier: String?,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?
    ): Result<HikePhoto> = addPickedPhoto(
        hikeId = hikeId,
        bytes = bytes,
        assetLocalIdentifier = assetLocalIdentifier,
        fallbackCoordinate = fallbackCoordinate,
        placeId = placeId,
        selectionPlan = searchPlanLoader.newSelection(hikeId)
    )

    private suspend fun addPickedPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        assetLocalIdentifier: String?,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?,
        selectionPlan: HikePhotoSearchPlanLoader.SelectionScope
    ): Result<HikePhoto> = withContext(ioDispatcher) {
        if (shouldFailFirstSave()) {
            Result.failure(IOException("Simulated photo import failure"))
        } else {
            runPhotoCatching {
                val extension = ImageDataFormat.detectExtension(bytes)
                    ?.takeIf { withContext(defaultDispatcher) { canOpen(bytes) } }
                    ?: return@runPhotoCatching Result.failure(IOException("Unsupported image format"))
                val existing = findExistingByAsset(hikeId, assetLocalIdentifier, placeId)
                if (existing != null) {
                    Result.success(restoreMissingOriginal(hikeId, existing, bytes, extension))
                } else {
                    persistPickedBytes(
                        hikeId = hikeId,
                        bytes = bytes,
                        extension = extension,
                        assetLocalIdentifier = assetLocalIdentifier,
                        fallbackCoordinate = fallbackCoordinate,
                        placeId = placeId,
                        selectionPlan = selectionPlan
                    )
                }
            }
        }
    }

    suspend fun addPickedPhotoUri(
        hikeId: HikeId,
        uriString: String,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?
    ): Result<HikePhoto> = addPickedPhotoUri(
        hikeId = hikeId,
        uriString = uriString,
        fallbackCoordinate = fallbackCoordinate,
        placeId = placeId,
        selectionPlan = searchPlanLoader.newSelection(hikeId)
    )

    suspend fun addPickedPhotoUris(
        hikeId: HikeId,
        uriStrings: List<String>,
        placeId: String?,
        fallbackCoordinate: suspend () -> GeoCoordinate?,
        shouldContinue: () -> Boolean
    ): List<Result<HikePhoto>> {
        val selectionPlan = searchPlanLoader.newSelection(hikeId)
        val results = ArrayList<Result<HikePhoto>>(uriStrings.size)
        for (uriString in uriStrings) {
            if (!shouldContinue()) break
            results.add(
                addPickedPhotoUri(
                    hikeId = hikeId,
                    uriString = uriString,
                    fallbackCoordinate = fallbackCoordinate(),
                    placeId = placeId,
                    selectionPlan = selectionPlan
                )
            )
        }
        return results
    }

    private suspend fun addPickedPhotoUri(
        hikeId: HikeId,
        uriString: String,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?,
        selectionPlan: HikePhotoSearchPlanLoader.SelectionScope
    ): Result<HikePhoto> {
        val payload = photoFileIo.readPickedUri(uriString)
            ?: return Result.failure(IOException("Unable to read picked photo"))
        return addPickedPhoto(
            hikeId = hikeId,
            bytes = payload.bytes,
            assetLocalIdentifier = payload.assetLocalIdentifier,
            fallbackCoordinate = fallbackCoordinate,
            placeId = placeId,
            selectionPlan = selectionPlan
        )
    }

    suspend fun addDiscoveredPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        match: LibraryPhotoMatch,
        expectedPlanFingerprint: Long
    ): Result<HikePhoto?> = withContext(ioDispatcher) {
        if (shouldFailFirstSave()) {
            Result.failure(IOException("Simulated discovered photo save failure"))
        } else {
            runPhotoCatching {
                val extension = ImageDataFormat.detectExtension(bytes)
                    ?: return@runPhotoCatching Result.failure(IOException("Unsupported image format"))
                val deduped = hikePhotoDao.findByHikeAndAssetId(hikeId.value, match.asset.localIdentifier)
                if (deduped != null) {
                    Result.success(deduped.toDomain())
                } else {
                    persistDiscoveredBytes(hikeId, bytes, extension, match, expectedPlanFingerprint)
                }
            }
        }
    }

    suspend fun removePhoto(hikeId: HikeId, photoId: String): Result<Unit> = withContext(ioDispatcher) {
        if (shouldFailFirstSave()) {
            Result.failure(IOException("Simulated photo removal failure"))
        } else {
            runPhotoCatching {
                val existing = hikePhotoDao.getById(photoId)?.takeIf { it.hikeId == hikeId.value }?.toDomain()
                if (existing != null) {
                    hikePhotoDao.deleteById(hikeId.value, photoId)
                    photoStore.deleteFiles(existing)
                }
                Result.success(Unit)
            }
        }
    }

    suspend fun prepareHikeArchiveFileName(
        hike: Hike,
        allowedMissingPhotoIds: Set<String> = emptySet()
    ): Result<HikeArchiveSavePlan> = withContext(ioDispatcher) {
        runPhotoCatching {
            val filesById = collectArchiveFiles(hike)
            val stem = HikePhotoArchiveBuilder.archiveStem(hike)
            val limits = archiveLimits()
            val plan = withContext(defaultDispatcher) {
                val hasPhoto = { photo: HikePhoto -> filesById.containsKey(photo.id) }
                val fileName = HikePhotoArchiveBuilder.validate(
                    hike = hike,
                    stem = stem,
                    hasPhoto = hasPhoto,
                    photoByteCount = { filesById[it.id]?.length() },
                    limits = limits,
                    allowedMissingPhotoIds = allowedMissingPhotoIds
                )
                HikeArchiveSavePlan(
                    fileName = fileName,
                    photoIds = HikePhotoArchiveBuilder.inspect(hike, hasPhoto).includedPhotoIds
                )
            }
            Result.success(plan)
        }
    }

    suspend fun exportHikeArchive(
        hike: Hike,
        allowedMissingPhotoIds: Set<String> = emptySet()
    ): Result<ExportedHikeArchive> = withContext(ioDispatcher) {
        runPhotoCatching {
            val bundle = prepareArchiveExport(hike, allowedMissingPhotoIds)
            val out = ByteArrayOutputStream()
            bundle.writeTo(out)
            Result.success(ExportedHikeArchive(fileName = bundle.prepared.fileName, zipBytes = out.toByteArray()))
        }
    }

    suspend fun exportHikeArchiveToUri(
        hike: Hike,
        uriString: String,
        allowedMissingPhotoIds: Set<String> = emptySet(),
        requiredPhotoIds: Set<String> = emptySet()
    ): Result<Unit> = withContext(ioDispatcher) {
        // The whole ZIP is staged before the destination is opened, so an original that goes
        // missing mid-write refuses the export without truncating a file the hiker chose to
        // replace. Once copying starts, writeStreamToUri deletes a partial file itself. Refused
        // before that, only the picker's still-empty document goes.
        var writeStarted = false
        try {
            runPhotoCatching {
                archiveStagingLock.withLock {
                    val staged = createStagedArchiveFile()
                    try {
                        val bundle = prepareArchiveExport(hike, allowedMissingPhotoIds, requiredPhotoIds)
                        staged.outputStream().buffered().use(bundle::writeTo)
                        writeStarted = true
                        photoFileIo.writeStreamToUri(uriString) { output ->
                            staged.inputStream().use { it.copyTo(output) }
                        }
                    } finally {
                        staged.delete()
                    }
                }
            }
        } finally {
            if (!writeStarted) {
                withContext(NonCancellable) { photoFileIo.deleteUriIfEmpty(uriString) }
            }
        }
    }

    /** Writes [hike] as [format] into the share cache for Android's share sheet. */
    suspend fun prepareShareFile(
        hike: Hike,
        format: HikeExportFormat,
        allowedMissingPhotoIds: Set<String> = emptySet()
    ): Result<PreparedShareFile> = when (format) {
        HikeExportFormat.GPX -> preparePlainGpxShare(hike)

        HikeExportFormat.PHOTO_ARCHIVE -> withContext(ioDispatcher) {
            runPhotoCatching {
                val bundle = prepareArchiveExport(hike, allowedMissingPhotoIds)
                shareFiles.write(bundle.prepared.fileName, format.mimeType, writeContent = bundle::writeTo)
            }
        }
    }

    private suspend fun preparePlainGpxShare(hike: Hike): Result<PreparedShareFile> {
        val context = currentCoroutineContext()
        var exceedsImportLimits = false
        return shareFiles.write(GpxExporter.fileName(hike), HikeExportFormat.GPX.mimeType) { output ->
            exceedsImportLimits = GpxExporter.writePlainGpx(hike, output, context::ensureActive).exceedsImportLimits()
        }.map { it.copy(exceedsGpxImportLimits = exceedsImportLimits) }
    }

    suspend fun discardPreparedHikeShare(prepared: PreparedShareFile) = shareFiles.discard(prepared)

    /** Writes the kept recording's GPX into the share cache under its file name. */
    suspend fun prepareGpxShareFile(exported: ExportedGpx): Result<PreparedShareFile> =
        shareFiles.write(exported.fileName, HikeExportFormat.GPX.mimeType) { output ->
            output.write(exported.xml.toByteArray(Charsets.UTF_8))
        }

    private suspend fun prepareArchiveExport(
        hike: Hike,
        allowedMissingPhotoIds: Set<String> = emptySet(),
        requiredPhotoIds: Set<String> = emptySet()
    ): PreparedArchiveExport {
        val filesById = collectArchiveFiles(hike)
        val stem = HikePhotoArchiveBuilder.archiveStem(hike)
        val limits = archiveLimits()
        val prepared = withContext(defaultDispatcher) {
            HikePhotoArchiveBuilder.prepareArchive(
                hike = hike,
                stem = stem,
                hasPhoto = { filesById.containsKey(it.id) },
                photoByteCount = { filesById[it.id]?.length() },
                limits = limits,
                allowedMissingPhotoIds = allowedMissingPhotoIds,
                requiredPhotoIds = requiredPhotoIds
            )
        }
        return PreparedArchiveExport(prepared = prepared, filesById = filesById)
    }

    /**
     * An empty file for one Save's ZIP in the staging folder, cleared first of whatever an export
     * cut short by the process dying left there: one Save stages at a time, under the lock.
     */
    private fun createStagedArchiveFile(): File {
        val stagingDir = archiveStagingDir()
        stagingDir.listFiles()?.forEach { it.delete() }
        if (!stagingDir.isDirectory && !stagingDir.mkdirs()) {
            throw IOException("Unable to create the archive staging folder")
        }
        return File.createTempFile(STAGED_ARCHIVE_PREFIX, ".zip", stagingDir)
    }

    private class PreparedArchiveExport(val prepared: PreparedHikeArchive, private val filesById: Map<String, File>) {
        fun writeTo(output: OutputStream) {
            prepared.writeTo(output) { photo ->
                // A file deleted since it was found reads as missing, which the writer refuses.
                filesById[photo.id]?.let { file ->
                    try {
                        file.inputStream()
                    } catch (_: FileNotFoundException) {
                        null
                    }
                }
            }
        }
    }

    private suspend fun collectArchiveFiles(hike: Hike): Map<String, File> {
        val ordered = hike.orderedPhotos
        val filesById = LinkedHashMap<String, File>(ordered.size)
        for (photo in ordered) {
            if (!photo.recordsPlaceOnly) {
                photoStore.originalFile(photo)?.let { filesById[photo.id] = it }
            }
        }
        return filesById
    }

    /**
     * Copies [photo]'s original into the share cache as `<hike title>-<position>.<extension>`.
     * A Wikimedia Commons copy gets its credit ([PhotoCreditNotice]) stamped into the copy's
     * metadata, never into the original, and handed back as [PreparedSharePhoto.creditText] for
     * the share's message; one in a format whose metadata Android cannot write goes as a JPEG, which
     * can carry the credit. The hiker's own photo goes byte for byte, with no Commons text.
     */
    suspend fun prepareSharePhotoFile(
        hikeTitle: String,
        positionOneBased: Int,
        photo: HikePhoto
    ): Result<PreparedSharePhoto> = withContext(ioDispatcher) {
        runPhotoCatching {
            val sourceBytes = photoStore.readOriginalBytes(photo)
                ?: return@runPhotoCatching Result.failure(IOException("Photo file is not on this device"))
            val credit = PhotoCreditNotice.of(photo, creditWording)
            val goesAsJpeg = credit != null && !PhotoMetadataCodec.canStampCredit(photo.pathExtension)
            val extension = if (goesAsJpeg) HikePhoto.DEFAULT_PATH_EXTENSION else photo.pathExtension
            val sharedBytes = if (goesAsJpeg) renderShareJpeg(sourceBytes) else sourceBytes
            val displayName = "${ShareFileNames.stem(hikeTitle)}-$positionOneBased.$extension"
            shareCache.photos.write(
                fileName = displayName,
                mimeType = ImageDataFormat.mimeType(extension),
                finish = { target ->
                    if (credit != null && !PhotoMetadataCodec.stampCreditMetadata(target, credit)) {
                        throw IOException("Unable to write photo attribution credit")
                    }
                }
            ) { output -> output.write(sharedBytes) }
                .map { prepared -> prepared.toSharePhoto().copy(creditText = credit?.text) }
        }
    }

    private suspend fun renderShareJpeg(bytes: ByteArray): ByteArray = withContext(defaultDispatcher) {
        PhotoBitmapEncoder.renderPreviewJpeg(
            source = ImageDecoder.createSource(bytes),
            maxEdgePx = SHARED_JPEG_MAX_EDGE_PX,
            quality = HikePhotoStore.CAMERA_JPEG_QUALITY
        )
    } ?: throw IOException("Unable to draw the photo to share")

    suspend fun measurePhotoStorageBytes(): Long = photoStore.totalStorageBytes()

    suspend fun reclaimOrphanedPhotos(): Result<Int> = withContext(ioDispatcher) {
        runPhotoCatching {
            val persisted = hikePhotoDao.getAll().map { it.toDomain() }
            val claimedOriginals = persisted.mapTo(HashSet()) { it.fileName }
            val claimedThumbnails = persisted.mapTo(HashSet()) { it.thumbnailFileName }
            val reclaimed = photoStore.reclaimOrphans(
                claimedFileNames = claimedOriginals,
                claimedThumbnailNames = claimedThumbnails,
                nowEpochMillis = clock.now().toEpochMilli()
            )
            shareCache.sweepExpired()
            cameraCaptureTempStore.sweepAbandoned()
            Result.success(reclaimed)
        }
    }

    suspend fun seedPhotosForHike(hike: Hike, count: Int, omitFiles: Boolean) = withContext(ioDispatcher) {
        val capped = count.coerceIn(0, MAX_SEEDED_PHOTOS)
        if (capped == 0) return@withContext
        val profile = withContext(defaultDispatcher) { RouteProfile.from(hike.route) }
        val totalDistance = profile.totalDistanceMeters
        val baseTime = hike.route.firstNotNullOfOrNull { it.timestampEpochMillis } ?: hike.dateEpochMillis
        val created = ArrayList<HikePhoto>(capped)
        for (index in 0 until capped) {
            val fraction = (index + 1).toDouble() / (capped + 1).toDouble()
            val coordinate = if (totalDistance > 0.0) {
                profile.coordinateAt(totalDistance * fraction)
            } else {
                hike.route.firstOrNull()?.coordinate
            }
            val bytes = withContext(defaultDispatcher) { SeededPhotoGenerator.generateJpeg(index) }
            val added = addCameraPhoto(
                hikeId = hike.id,
                rawBytes = bytes,
                capturedAtEpochMillis = baseTime + (index + 1) * SEED_PHOTO_STEP_MILLIS,
                coordinate = coordinate,
                placeId = null,
                saveToSystemLibrary = false
            ).getOrNull()
            if (added != null) created.add(added)
        }
        if (omitFiles && created.isNotEmpty()) {
            photoStore.deleteFiles(created)
        }
    }

    private fun resolveCameraCaptureTimestamp(rawBytes: ByteArray, explicitMillis: Long?): Long =
        PhotoMetadataCodec.readMetadata(rawBytes).capturedAtEpochMillis
            ?: explicitMillis
            ?: clock.now().toEpochMilli()

    private suspend fun commitCameraPhotoRow(
        hikeId: HikeId,
        photoId: String,
        capturedAtEpochMillis: Long,
        coordinate: GeoCoordinate?,
        placeId: String?,
        writtenFile: File
    ): Result<HikePhoto> {
        val hikeExists = hikeDao.getHikeById(hikeId.value) != null
        if (!hikeExists) {
            writtenFile.delete()
            return Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
        }
        val verifiedPlaceId = resolveExistingPlaceId(hikeId, placeId)
        val photo = HikePhoto(
            id = photoId,
            hikeId = hikeId,
            capturedAtEpochMillis = capturedAtEpochMillis,
            pathExtension = HikePhoto.DEFAULT_PATH_EXTENSION,
            coordinate = coordinate,
            placeId = verifiedPlaceId
        )
        return try {
            hikePhotoDao.insert(photo.toEntity())
            Result.success(photo)
        } catch (error: SQLException) {
            photoStore.deleteFiles(photo)
            Result.failure(error)
        }
    }

    private suspend fun persistPickedBytes(
        hikeId: HikeId,
        bytes: ByteArray,
        extension: String,
        assetLocalIdentifier: String?,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?,
        selectionPlan: HikePhotoSearchPlanLoader.SelectionScope
    ): Result<HikePhoto> {
        val metadata = withContext(defaultDispatcher) { PhotoMetadataCodec.readMetadata(bytes) }
        val nowMillis = clock.now().toEpochMilli()
        val photoId = UUID.randomUUID().toString()
        photoStore.writeOriginal(photoId, bytes, extension).getOrElse {
            return Result.failure(it)
        }
        val normalizedAssetId = assetLocalIdentifier?.takeIf { id -> id.isNotBlank() }
        var committed: Result<HikePhoto>? = null
        var attempts = 0
        while (committed == null && attempts < MAX_PICKED_PLACEMENT_ATTEMPTS) {
            attempts++
            val activePlan = if (placeId == null) selectionPlan.resolveCurrent() else null
            val resolution = withContext(defaultDispatcher) {
                PickedPhotoPlacement.resolve(
                    metadata = metadata,
                    plan = activePlan,
                    fallbackCoordinate = fallbackCoordinate,
                    nowEpochMillis = nowMillis
                )
            }
            committed = rowWriter.commitPicked(
                hikeId = hikeId,
                candidate = HikePhoto(
                    id = photoId,
                    hikeId = hikeId,
                    capturedAtEpochMillis = resolution.capturedAtEpochMillis,
                    pathExtension = extension,
                    coordinate = resolution.coordinate,
                    assetLocalIdentifier = normalizedAssetId,
                    matchEvidence = resolution.matchEvidence,
                    placeId = resolveExistingPlaceId(hikeId, placeId)
                ),
                planFingerprint = activePlan?.fingerprint,
                findExisting = { findExistingByAsset(hikeId, normalizedAssetId, placeId) }
            )
        }
        return committed ?: run {
            photoStore.deleteFiles(
                HikePhoto(id = photoId, hikeId = hikeId, capturedAtEpochMillis = nowMillis, pathExtension = extension)
            )
            Result.failure(IOException("The hike's route kept changing while the photo was placed"))
        }
    }

    private suspend fun persistDiscoveredBytes(
        hikeId: HikeId,
        bytes: ByteArray,
        extension: String,
        match: LibraryPhotoMatch,
        expectedPlanFingerprint: Long
    ): Result<HikePhoto?> {
        val photoId = UUID.randomUUID().toString()
        photoStore.writeOriginal(photoId, bytes, extension).getOrElse {
            return Result.failure(it)
        }
        val normalizedAssetId = match.asset.localIdentifier.takeIf { it.isNotBlank() }
        return rowWriter.commitDiscovered(
            hikeId = hikeId,
            candidate = HikePhoto(
                id = photoId,
                hikeId = hikeId,
                capturedAtEpochMillis = match.asset.createdAtEpochMillis,
                pathExtension = extension,
                coordinate = match.coordinate,
                assetLocalIdentifier = normalizedAssetId,
                matchEvidence = match.evidence
            ),
            expectedFingerprint = expectedPlanFingerprint
        )
    }

    /**
     * Resolves the photo that currently owns [assetLocalIdentifier] and refiles it under a still
     * valid [requestedPlaceId] in one transaction, so a camera capture taking over the asset in the
     * meantime is the one refiled and returned, never a row that is already gone.
     */
    private suspend fun findExistingByAsset(
        hikeId: HikeId,
        assetLocalIdentifier: String?,
        requestedPlaceId: String?
    ): HikePhoto? {
        val assetId = assetLocalIdentifier?.takeIf { it.isNotBlank() } ?: return null
        return database.withTransaction {
            val existing = hikePhotoDao.findByHikeAndAssetId(hikeId.value, assetId)
                ?: return@withTransaction null
            val targetPlaceId = resolveExistingPlaceId(hikeId, requestedPlaceId)
            if (targetPlaceId != null && existing.placeId != targetPlaceId) {
                val updatedRows = hikePhotoDao.updatePlaceId(hikeId.value, existing.id, targetPlaceId)
                check(updatedRows == 1) { "Failed to refile photo ${existing.id}: updated $updatedRows rows" }
                existing.copy(placeId = targetPlaceId).toDomain()
            } else {
                existing.toDomain()
            }
        }
    }

    /**
     * A photo the hike holds whose original file is gone takes the picked bytes back under its own
     * ID, keeping its date, position and place, so picking it again mends it rather than leaving a
     * place with a blank photo. Best effort: a failed write leaves the photo as it was.
     */
    private suspend fun restoreMissingOriginal(
        hikeId: HikeId,
        existing: HikePhoto,
        bytes: ByteArray,
        extension: String
    ): HikePhoto {
        val restored = !existing.recordsPlaceOnly &&
            !photoStore.hasOriginalFile(existing) &&
            photoStore.writeOriginal(existing.id, bytes, extension).isSuccess
        return if (restored && extension != existing.pathExtension) {
            hikePhotoDao.updatePathExtension(hikeId.value, existing.id, extension)
            existing.copy(pathExtension = extension)
        } else {
            existing
        }
    }

    private suspend fun resolveExistingPlaceId(hikeId: HikeId, placeId: String?): String? {
        val id = placeId?.takeIf { it.isNotBlank() } ?: return null
        val entity = trailPointDao.getById(id)
        return if (entity != null && entity.hikeId == hikeId.value) id else null
    }

    private suspend fun <T> runPhotoCatching(block: suspend () -> Result<T>): Result<T> = try {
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

    private companion object {
        const val STAGED_ARCHIVE_PREFIX = "hike-archive-"
        const val MAX_SEEDED_PHOTOS = 24

        /** Keeps the one full bitmap a drawn copy needs under 64 MiB. */
        const val SHARED_JPEG_MAX_EDGE_PX = 4096
        const val SEED_PHOTO_STEP_MILLIS = 60_000L

        /** Placements of one picked photo before a route edited faster than it is placed fails it. */
        const val MAX_PICKED_PLACEMENT_ATTEMPTS = 3
    }
}
