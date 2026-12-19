package app.openhikes.core.data

import android.database.SQLException
import android.database.sqlite.SQLiteConstraintException
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikePhotoArchiveBuilder
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.common.photos.PhotoCreditWording
import app.openhikes.core.common.photos.PreparedHikeArchive
import app.openhikes.core.database.RouteBlobCodec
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
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.PickedPhotoPlacement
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
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikeWalkDao: HikeWalkDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    private val photoLibraryMirror: PhotoLibraryMirror,
    private val photoFileIo: PhotoFileIo,
    private val cameraCaptureTempStore: CameraCaptureTempStore,
    private val clock: OpenHikesClock,
    private val shouldFailFirstSave: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val shareCache: ShareCache,
    private val creditWording: PhotoCreditWording,
    private val archiveStagingDir: () -> File,
    private val archiveLimits: () -> HikeArchiveLimits = { HikeArchiveLimits() }
) {
    private val shareFiles = shareCache.hikes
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
            runPhotoCatching {
                val resolvedTime = resolveCameraCaptureTimestamp(rawBytes, capturedAtEpochMillis)
                val photoId = UUID.randomUUID().toString()
                val writeResult = photoStore.writeCameraJpeg(photoId, rawBytes)
                val writtenFile = writeResult.getOrNull()
                if (writtenFile == null) {
                    Result.failure(writeResult.exceptionOrNull() ?: IOException("Unable to store photo"))
                } else {
                    val committed = commitCameraPhotoRow(
                        hikeId = hikeId,
                        photoId = photoId,
                        capturedAtEpochMillis = resolvedTime,
                        coordinate = coordinate,
                        placeId = placeId,
                        writtenFile = writtenFile
                    )
                    committed.onSuccess { saved ->
                        if (saveToSystemLibrary) {
                            mirrorCapturedPhotoBestEffort(saved, writtenFile)
                        }
                    }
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
    ): Result<HikePhoto> = withContext(ioDispatcher) {
        if (shouldFailFirstSave()) {
            Result.failure(IOException("Simulated photo import failure"))
        } else {
            runPhotoCatching {
                val extension = ImageDataFormat.detectExtension(bytes)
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
                        placeId = placeId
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
    ): Result<HikePhoto> {
        val payload = photoFileIo.readPickedUri(uriString)
            ?: return Result.failure(IOException("Unable to read picked photo"))
        return addPickedPhoto(
            hikeId = hikeId,
            bytes = payload.bytes,
            assetLocalIdentifier = payload.assetLocalIdentifier,
            fallbackCoordinate = fallbackCoordinate,
            placeId = placeId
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
        HikeExportFormat.GPX -> prepareGpxShareFile(withContext(defaultDispatcher) { GpxExporter.export(hike) })

        HikeExportFormat.PHOTO_ARCHIVE -> withContext(ioDispatcher) {
            runPhotoCatching {
                val bundle = prepareArchiveExport(hike, allowedMissingPhotoIds)
                shareFiles.write(bundle.prepared.fileName, format.mimeType, writeContent = bundle::writeTo)
            }
        }
    }

    /** Writes [exported] into the share cache under its file name, as a hike's GPX share is written. */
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
     * the share's message; the hiker's own photo goes byte for byte, with no Commons text.
     */
    suspend fun prepareSharePhotoFile(
        hikeTitle: String,
        positionOneBased: Int,
        photo: HikePhoto
    ): Result<PreparedSharePhoto> = withContext(ioDispatcher) {
        runPhotoCatching {
            val sourceBytes = photoStore.readOriginalBytes(photo)
                ?: return@runPhotoCatching Result.failure(IOException("Photo file is not on this device"))
            val displayName = "${ShareFileNames.stem(hikeTitle)}-$positionOneBased.${photo.pathExtension}"
            val credit = PhotoCreditNotice.of(photo, creditWording)
            shareCache.photos.write(
                fileName = displayName,
                mimeType = ImageDataFormat.mimeType(photo.pathExtension),
                finish = { target ->
                    if (credit != null && !PhotoMetadataCodec.stampCreditMetadata(target, credit)) {
                        throw IOException("Unable to write photo attribution credit")
                    }
                }
            ) { output -> output.write(sourceBytes) }
                .map { prepared -> prepared.toSharePhoto().copy(creditText = credit?.text) }
        }
    }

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
        placeId: String?
    ): Result<HikePhoto> {
        val initialPlan = if (placeId == null) buildSearchPlan(hikeId) else null
        val metadata = withContext(defaultDispatcher) { PhotoMetadataCodec.readMetadata(bytes) }
        val nowMillis = clock.now().toEpochMilli()
        val photoId = UUID.randomUUID().toString()
        photoStore.writeOriginal(photoId, bytes, extension).getOrElse {
            return Result.failure(it)
        }
        val activePlan = if (placeId == null) {
            val latest = buildSearchPlan(hikeId)
            if (latest != null && initialPlan != null && latest.fingerprint != initialPlan.fingerprint) {
                latest
            } else {
                initialPlan
            }
        } else {
            null
        }
        val resolution = withContext(defaultDispatcher) {
            PickedPhotoPlacement.resolve(
                metadata = metadata,
                plan = activePlan,
                fallbackCoordinate = fallbackCoordinate,
                nowEpochMillis = nowMillis
            )
        }
        return commitPickedPhotoRow(
            hikeId = hikeId,
            photoId = photoId,
            extension = extension,
            capturedAtEpochMillis = resolution.capturedAtEpochMillis,
            coordinate = resolution.coordinate,
            matchEvidence = resolution.matchEvidence,
            assetLocalIdentifier = assetLocalIdentifier,
            placeId = placeId
        )
    }

    private suspend fun commitPickedPhotoRow(
        hikeId: HikeId,
        photoId: String,
        extension: String,
        capturedAtEpochMillis: Long,
        coordinate: GeoCoordinate?,
        matchEvidence: PhotoMatchEvidence?,
        assetLocalIdentifier: String?,
        placeId: String?
    ): Result<HikePhoto> {
        val normalizedAssetId = assetLocalIdentifier?.takeIf { it.isNotBlank() }
        val candidate = HikePhoto(
            id = photoId,
            hikeId = hikeId,
            capturedAtEpochMillis = capturedAtEpochMillis,
            pathExtension = extension,
            coordinate = coordinate,
            assetLocalIdentifier = normalizedAssetId,
            matchEvidence = matchEvidence,
            placeId = resolveExistingPlaceId(hikeId, placeId)
        )
        val hikeExists = hikeDao.getHikeById(hikeId.value) != null
        return if (!hikeExists) {
            photoStore.deleteFiles(candidate)
            Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
        } else {
            insertPickedPhotoAtomically(hikeId, candidate, normalizedAssetId, placeId)
        }
    }

    private suspend fun insertPickedPhotoAtomically(
        hikeId: HikeId,
        candidate: HikePhoto,
        normalizedAssetId: String?,
        requestedPlaceId: String?
    ): Result<HikePhoto> = try {
        val insertedRowId = hikePhotoDao.insert(candidate.toEntity())
        if (insertedRowId != -1L) {
            Result.success(candidate)
        } else {
            photoStore.deleteFiles(candidate)
            val winner = findExistingByAsset(hikeId, normalizedAssetId, requestedPlaceId)
            if (winner != null) {
                Result.success(winner)
            } else {
                Result.failure(IOException("Duplicate photo conflict for ${candidate.id}"))
            }
        }
    } catch (error: SQLException) {
        photoStore.deleteFiles(candidate)
        Result.failure(error)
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
        val candidate = HikePhoto(
            id = photoId,
            hikeId = hikeId,
            capturedAtEpochMillis = match.asset.createdAtEpochMillis,
            pathExtension = extension,
            coordinate = match.coordinate,
            assetLocalIdentifier = normalizedAssetId,
            matchEvidence = match.evidence
        )
        val currentPlan = buildSearchPlan(hikeId)
        val pinStillHolds = currentPlan != null && currentPlan.fingerprint == expectedPlanFingerprint
        return if (!pinStillHolds) {
            photoStore.deleteFiles(candidate)
            Result.success(null)
        } else {
            insertDiscoveredPhotoAtomically(hikeId, candidate, normalizedAssetId)
        }
    }

    private suspend fun insertDiscoveredPhotoAtomically(
        hikeId: HikeId,
        candidate: HikePhoto,
        normalizedAssetId: String?
    ): Result<HikePhoto?> = try {
        val insertedRowId = hikePhotoDao.insert(candidate.toEntity())
        if (insertedRowId != -1L) {
            Result.success(candidate)
        } else {
            photoStore.deleteFiles(candidate)
            val winner = normalizedAssetId?.let { hikePhotoDao.findByHikeAndAssetId(hikeId.value, it)?.toDomain() }
            Result.success(winner)
        }
    } catch (error: SQLException) {
        photoStore.deleteFiles(candidate)
        Result.failure(error)
    }

    private suspend fun mirrorCapturedPhotoBestEffort(photo: HikePhoto, writtenFile: File) {
        val bytes = runCatching { writtenFile.readBytes() }.getOrNull() ?: return
        val mirroredAssetId = photoLibraryMirror.saveCameraPhoto(
            jpegBytes = bytes,
            capturedAtEpochMillis = photo.capturedAtEpochMillis,
            coordinate = photo.coordinate
        ).getOrNull()?.takeIf { it.isNotBlank() } ?: return
        try {
            linkOrDeduplicateMirroredAsset(photo, mirroredAssetId)
        } catch (_: SQLiteConstraintException) {
            runCatching { linkOrDeduplicateMirroredAsset(photo, mirroredAssetId) }
        }
    }

    private suspend fun linkOrDeduplicateMirroredAsset(photo: HikePhoto, mirroredAssetId: String) {
        val concurrentDuplicate = hikePhotoDao.findByHikeAndAssetId(photo.hikeId.value, mirroredAssetId)
        if (concurrentDuplicate != null && concurrentDuplicate.id != photo.id) {
            val mergedPlaceId = photo.placeId ?: concurrentDuplicate.placeId
            hikePhotoDao.updatePlaceId(photo.hikeId.value, photo.id, mergedPlaceId)
            hikePhotoDao.deleteById(photo.hikeId.value, concurrentDuplicate.id)
            hikePhotoDao.linkAssetIdentifier(photo.hikeId.value, photo.id, mirroredAssetId)
            photoStore.deleteFiles(concurrentDuplicate.toDomain())
        } else {
            hikePhotoDao.linkAssetIdentifier(photo.hikeId.value, photo.id, mirroredAssetId)
        }
    }

    private suspend fun findExistingByAsset(
        hikeId: HikeId,
        assetLocalIdentifier: String?,
        requestedPlaceId: String?
    ): HikePhoto? {
        val assetId = assetLocalIdentifier?.takeIf { it.isNotBlank() }
        val existing = assetId?.let { hikePhotoDao.findByHikeAndAssetId(hikeId.value, it) }
        return if (existing == null) {
            null
        } else {
            val targetPlaceId = resolveExistingPlaceId(hikeId, requestedPlaceId)
            if (targetPlaceId != null && existing.placeId != targetPlaceId) {
                hikePhotoDao.updatePlaceId(hikeId.value, existing.id, targetPlaceId)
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

    private suspend fun buildSearchPlan(hikeId: HikeId): HikePhotoSearchPlan? {
        hikeDao.getHikeById(hikeId.value) ?: return null
        val chunks = hikeDao.getRouteChunks(hikeId.value)
        val route = withContext(defaultDispatcher) {
            RouteBlobCodec.decodeChunksOrEmpty(chunks.sortedBy { it.chunkIndex }.map { it.chunkBlob })
        }
        val walks = hikeWalkDao.getByHikeId(hikeId.value).map { it.toDomain() }
        return withContext(defaultDispatcher) {
            HikePhotoSearchPlan.build(route = route, walks = walks, profileRoute = true)
        }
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
        const val SEED_PHOTO_STEP_MILLIS = 60_000L
    }
}
