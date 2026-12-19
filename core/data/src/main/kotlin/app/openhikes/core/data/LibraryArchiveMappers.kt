package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPendingCommunityPhoto
import app.openhikes.core.common.backup.ArchivedPhoto
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedRouteStyle
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikeOriginalRouteChunkEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRawRouteChunkEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.database.entity.PendingCommonsPhotoEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteAssembly
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.TrailPoint
import kotlinx.serialization.json.Json

/**
 * One hike's portable rows read together inside a transaction, so a backup never pairs a hike with
 * a route or photos from before or after a concurrent edit.
 */
internal class LibraryHikeSnapshot(
    val hike: HikeEntity,
    val routeChunks: List<HikeRouteChunkEntity>,
    val originalRouteChunks: List<HikeOriginalRouteChunkEntity>,
    val rawRouteChunks: List<HikeRawRouteChunkEntity>,
    val places: List<TrailPointEntity>,
    val walks: List<HikeWalkEntity>,
    val photos: List<HikePhotoEntity>,
    val pendingCommunityPhotos: List<PendingCommonsPhotoEntity> = emptyList()
)

/**
 * The rows a restored hike adds to the portable library, plus its derived device-local cache.
 */
@Suppress("LongParameterList") // One field per table a restored hike writes.
internal class RestoredHikeRows(
    val hike: HikeEntity,
    val routeChunks: List<HikeRouteChunkEntity>,
    val originalRouteChunks: List<HikeOriginalRouteChunkEntity>,
    val rawRouteChunks: List<HikeRawRouteChunkEntity>,
    val places: List<TrailPointEntity>,
    val walks: List<HikeWalkEntity>,
    val photos: List<HikePhotoEntity>,
    val pendingCommunityPhotos: List<PendingCommonsPhotoEntity>,
    val localState: HikeLocalStateEntity
)

private data class DecodedBackupRoutes(
    val current: List<RouteCoordinate>,
    val original: List<RouteCoordinate>,
    val raw: List<RouteCoordinate>
)

/**
 * The archive record for [this] snapshot, or `null` when any stored route line fails strict backup
 * decoding (corrupt bytes, missing/out-of-order chunks, unexpected point count, or incoherent edit
 * references) or its stored edit no longer decodes. [photoFiles] names the archive path of each
 * photo whose original is on this phone; the photo-library asset id is device-bound and is never
 * written.
 */
internal fun LibraryHikeSnapshot.toArchivedHikeOrNull(photoFiles: Map<String, String>): ArchivedHike? {
    val routeEdit = decodeRouteEdit(hike.routeEditJson)
    val routes = decodeBackupRoutes(routeEdit) ?: return null
    return ArchivedHike(
        id = hike.id,
        title = hike.title,
        customName = hike.customName,
        distanceMeters = hike.distanceMeters,
        durationSeconds = hike.durationSeconds,
        dateEpochMillis = hike.dateEpochMillis,
        style = ArchivedRouteStyle(
            tintHex = hike.tintHex,
            borderHex = hike.routeBorderHex,
            widthDp = hike.routeWidthDp,
            linePattern = hike.routeLinePatternId
        ),
        autoFollowEnabled = hike.autoFollowEnabled,
        trackDescription = hike.trackDescription,
        author = hike.author,
        keywords = hike.keywords,
        importedFromListingId = hike.importedFromListingId,
        commonsPhotosAsked = hike.commonsPhotosAsked,
        routeEdit = routeEdit?.let(LibraryArchiveCodec::encodeRouteEdit),
        surfaceMetersByCategory = decodeBreakdownMeters(hike.surfaceMetersJson),
        difficultyMetersByGrade = decodeBreakdownMeters(hike.difficultyMetersJson),
        route = routes.current.map(ArchivedRoutePoint::from),
        originalRoute = routes.original.map(ArchivedRoutePoint::from),
        rawRoute = routes.raw.map(ArchivedRoutePoint::from),
        places = places.sortedBy { it.sortOrder }.map { it.toArchivedPlace() },
        walks = walks.sortedBy { it.startedAtEpochMillis }.map { it.toArchivedWalk() },
        photos = photos.map { it.toArchivedPhoto(photoFiles[it.id]) },
        pendingCommunityPhotos = pendingCommunityPhotos.map { pending ->
            ArchivedPendingCommunityPhoto(
                commonsId = pending.commonsId,
                pageId = pending.pageId,
                latitude = pending.latitude,
                longitude = pending.longitude,
                capturedAtEpochMillis = pending.capturedAtEpochMillis,
                thumbnailUrl = pending.thumbnailUrl,
                creditJson = pending.creditJson,
                distanceAlongRouteMeters = pending.distanceAlongRouteMeters?.takeIf { it.isFinite() }
            )
        }
    )
}

private fun LibraryHikeSnapshot.decodeBackupRoutes(routeEdit: RouteEdit?): DecodedBackupRoutes? {
    val current = decodeCurrentRouteForBackup(hike.routePointCount, routeChunks)
    val original = decodeAuxiliaryRouteForBackup(
        chunks = originalRouteChunks.map { chunk -> chunk.chunkIndex to chunk.chunkBlob },
        required = routeEdit?.original != null
    )
    val raw = when (val expectedRawPoints = hike.rawRoutePointCount) {
        // Rows from before the count was kept: only an edit that reads the trace proves it existed.
        null -> decodeAuxiliaryRouteForBackup(
            chunks = rawRouteChunks.map { chunk -> chunk.chunkIndex to chunk.chunkBlob },
            required = routeEdit?.assembly?.checks?.isNotEmpty() == true
        )
        else -> decodeCountedRouteForBackup(
            expectedPointCount = expectedRawPoints,
            chunks = rawRouteChunks.map { chunk -> chunk.chunkIndex to chunk.chunkBlob }
        )
    }
    // A stored edit that no longer decodes is unreadable (as the route editor reads it), not absent.
    val editReadable = hike.routeEditJson == null || routeEdit != null
    val valid = editReadable &&
        current != null &&
        original != null &&
        raw != null &&
        (routeEdit == null || isBackupRouteEditCoherent(routeEdit, current, original, raw))
    return if (valid) DecodedBackupRoutes(current = current, original = original, raw = raw) else null
}

private fun decodeCurrentRouteForBackup(
    expectedPointCount: Int,
    chunks: List<HikeRouteChunkEntity>
): List<RouteCoordinate>? = decodeCountedRouteForBackup(
    expectedPointCount = expectedPointCount,
    chunks = chunks.map { it.chunkIndex to it.chunkBlob }
)

private fun decodeCountedRouteForBackup(
    expectedPointCount: Int,
    chunks: List<Pair<Int, ByteArray>>
): List<RouteCoordinate>? = when {
    expectedPointCount < 0 -> null
    chunks.isEmpty() -> if (expectedPointCount == 0) emptyList() else null
    else -> runCatching {
        RouteBlobCodec.decodeIndexedChunksStrict(chunks)
    }.getOrNull()?.takeIf { it.size == expectedPointCount }
}

private fun decodeAuxiliaryRouteForBackup(
    chunks: List<Pair<Int, ByteArray>>,
    required: Boolean
): List<RouteCoordinate>? = when {
    chunks.isEmpty() -> if (required) null else emptyList()
    else -> runCatching {
        RouteBlobCodec.decodeIndexedChunksStrict(chunks)
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}

private fun isBackupRouteEditCoherent(
    edit: RouteEdit,
    currentRoute: List<RouteCoordinate>,
    originalRoute: List<RouteCoordinate>,
    rawRoute: List<RouteCoordinate>
): Boolean {
    val assembly = edit.assembly ?: return true
    val savedSize = if (originalRoute.isNotEmpty()) originalRoute.size else currentRoute.size
    val piecesValid = assembly.pieces.all { piece ->
        when (piece) {
            is RouteAssembly.Piece.Kept -> piece.range.isValidFor(savedSize)
            is RouteAssembly.Piece.Check -> true
        }
    }
    val checksValid = assembly.checks.all { check ->
        check.savedRange.isValidFor(savedSize) && check.rawRange.isValidFor(rawRoute.size)
    }
    return piecesValid && checksValid
}

private fun TrailPointEntity.toArchivedPlace(): ArchivedPlace {
    val place = toDomain()
    return ArchivedPlace(
        id = id,
        latitude = latitude,
        longitude = longitude,
        elevationMeters = elevationMeters?.takeIf { it.isFinite() },
        name = name,
        symbol = symbol,
        note = note,
        osm = place.osm?.let(LibraryArchiveCodec::encodeOsm),
        createdAtEpochMillis = createdAtEpochMillis
    )
}

private fun HikeWalkEntity.toArchivedWalk(): ArchivedWalk {
    val walk = toDomain()
    return ArchivedWalk(
        id = id,
        startedAtEpochMillis = startedAtEpochMillis,
        endedAtEpochMillis = endedAtEpochMillis,
        distanceMeters = distanceMeters,
        durationSeconds = durationSeconds,
        coveredIntervals = walk.coveredIntervals,
        furthestDistanceMeters = furthestDistanceMeters,
        routeDistanceMeters = routeDistanceMeters,
        endReason = walk.endReason.storedId,
        routeRevision = routeRevision
    )
}

private fun HikePhotoEntity.toArchivedPhoto(file: String?): ArchivedPhoto {
    val photo = toDomain()
    return ArchivedPhoto(
        id = id,
        capturedAtEpochMillis = capturedAtEpochMillis,
        pathExtension = pathExtension,
        latitude = photo.coordinate?.latitude,
        longitude = photo.coordinate?.longitude,
        matchEvidence = photo.matchEvidence?.storedId,
        importedFromListingId = importedFromListingId,
        importedAuthorName = importedAuthorName,
        sentToCommunityAtEpochMillis = sentToCommunityAtEpochMillis,
        isPlaceOnly = isPlaceOnly,
        placeId = placeId,
        license = photo.license,
        file = file
    )
}

/**
 * Rows for a sanitized [ArchivedHike]. [photoExtensions] holds the extension of every photo whose
 * original was written to the photo store, which wins over the record's claim.
 */
internal fun ArchivedHike.toRestoredRows(photoExtensions: Map<String, String>): RestoredHikeRows {
    val currentRoute = route.map(ArchivedRoutePoint::toRouteCoordinate)
    val stats = HikeRouteStatistics.from(distanceMeters, currentRoute)
    return RestoredHikeRows(
        hike = toHikeEntity(currentRoute.size),
        routeChunks = encodeRoute(currentRoute) { index, blob -> HikeRouteChunkEntity(id, index, blob) },
        originalRouteChunks = encodeRoute(originalRoute.map(ArchivedRoutePoint::toRouteCoordinate)) { index, blob ->
            HikeOriginalRouteChunkEntity(id, index, blob)
        },
        rawRouteChunks = encodeRoute(rawRoute.map(ArchivedRoutePoint::toRouteCoordinate)) { index, blob ->
            HikeRawRouteChunkEntity(id, index, blob)
        },
        places = places.mapIndexed { index, place -> place.toTrailPoint(id).toEntity(id, sortOrder = index) },
        walks = walks.map { it.toEntity(id) },
        photos = photos.map { photo -> photo.toEntity(id, photoExtensions[photo.id]) },
        pendingCommunityPhotos = pendingCommunityPhotos.map { pending ->
            PendingCommonsPhotoEntity(
                hikeId = id,
                commonsId = pending.commonsId,
                pageId = pending.pageId,
                latitude = pending.latitude,
                longitude = pending.longitude,
                capturedAtEpochMillis = pending.capturedAtEpochMillis,
                thumbnailUrl = pending.thumbnailUrl,
                creditJson = pending.creditJson,
                distanceAlongRouteMeters = pending.distanceAlongRouteMeters
            )
        },
        localState = HikeLocalStateEntity(
            hikeId = id,
            listOrder = null,
            climbMeters = stats.elevationGainMeters,
            descentMeters = stats.elevationLossMeters,
            elevationRouteRevision = RouteElevationRevision.of(currentRoute),
            ownsRecordingDraft = false,
            autoSavedTileKeysJson = "[]"
        )
    )
}

private fun ArchivedHike.toHikeEntity(routePointCount: Int): HikeEntity = HikeEntity(
    id = id,
    title = title,
    customName = customName,
    distanceMeters = distanceMeters,
    durationSeconds = durationSeconds,
    dateEpochMillis = dateEpochMillis,
    tintHex = style.tintHex,
    routeWidthDp = style.widthDp,
    routeLinePatternId = style.linePattern,
    routeBorderHex = style.borderHex,
    isRecording = false,
    autoFollowEnabled = autoFollowEnabled,
    trackDescription = trackDescription,
    author = author,
    keywords = keywords,
    routePointCount = routePointCount,
    routeEditJson = routeEdit?.let(LibraryArchiveCodec::decodeRouteEdit)?.let(::encodeRouteEdit),
    surfaceMetersJson = encodeBreakdownMeters(surfaceMetersByCategory),
    difficultyMetersJson = encodeBreakdownMeters(difficultyMetersByGrade),
    importedFromListingId = importedFromListingId,
    rawRoutePointCount = rawRoute.size,
    commonsPhotosAsked = commonsPhotosAsked
)

private inline fun <T> encodeRoute(route: List<RouteCoordinate>, chunk: (Int, ByteArray) -> T): List<T> =
    if (route.isEmpty()) emptyList() else RouteBlobCodec.encodeChunked(route).mapIndexed(chunk)

private fun ArchivedPlace.toTrailPoint(hikeId: String): TrailPoint = TrailPoint(
    id = id,
    hikeId = HikeId(hikeId),
    coordinate = GeoCoordinate(latitude = latitude, longitude = longitude),
    elevationMeters = elevationMeters,
    name = name,
    symbol = symbol,
    note = note,
    osm = osm?.let(LibraryArchiveCodec::decodeOsm),
    createdAtEpochMillis = createdAtEpochMillis
)

private fun ArchivedWalk.toEntity(hikeId: String): HikeWalkEntity = HikeWalkEntity(
    id = id,
    hikeId = hikeId,
    startedAtEpochMillis = startedAtEpochMillis,
    endedAtEpochMillis = endedAtEpochMillis,
    distanceMeters = distanceMeters,
    durationSeconds = durationSeconds,
    coveredIntervalsJson = Json.encodeToString(coveredIntervals),
    furthestDistanceMeters = furthestDistanceMeters,
    routeDistanceMeters = routeDistanceMeters,
    endReasonId = endReason,
    routeRevision = routeRevision
)

private fun ArchivedPhoto.toEntity(hikeId: String, writtenExtension: String?): HikePhotoEntity = HikePhotoEntity(
    id = id,
    hikeId = hikeId,
    capturedAtEpochMillis = capturedAtEpochMillis,
    pathExtension = writtenExtension ?: pathExtension,
    latitude = latitude,
    longitude = longitude,
    assetLocalIdentifier = null,
    matchEvidenceId = matchEvidence,
    importedFromListingId = importedFromListingId,
    importedAuthorName = importedAuthorName,
    sentToCommunityAtEpochMillis = sentToCommunityAtEpochMillis,
    isPlaceOnly = isPlaceOnly,
    placeId = placeId,
    licenseJson = license?.let { Json.encodeToString(it) }
)
