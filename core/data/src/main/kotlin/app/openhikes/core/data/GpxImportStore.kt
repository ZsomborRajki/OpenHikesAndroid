package app.openhikes.core.data

import android.database.SQLException
import androidx.room.withTransaction
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.gpx.GpxTrackPicker
import app.openhikes.core.common.gpx.PickedGpxTrack
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.TrailPlaceHolding
import app.openhikes.core.model.TrailPoint
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Helper persisting parsed GPX tracks and their initial local elevation cache off the main thread.
 */
@Suppress("LongParameterList") // The DAOs, dispatchers and clock each stay a separate test seam.
internal class GpxImportStore(
    private val titleWords: HikeTitleWords,
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikePhotoDao: HikePhotoDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val routeCommits: TrailRouteCommits = TrailRouteCommits()
) {
    /**
     * Reads [bytes] through the bounded parse and keeps the tracks [chooser] picks, all of them in
     * one transaction. A file of one track is never asked about; choosing none keeps nothing.
     */
    suspend fun importFile(bytes: ByteArray, fileName: String?, chooser: GpxTrackChooser): GpxImportResult {
        val parsed = withContext(defaultDispatcher) {
            GpxParser.parseContentsForImport(bytes, clock.nowEpochMillis())
        }
        val picked = when (parsed) {
            is GpxParseResult.Failure -> parsed
            is GpxParseResult.Success -> GpxTrackPicker.pick(parsed.value, fileName, chooser, titleWords)
        }
        return when (picked) {
            is GpxParseResult.Failure -> GpxImportResult.Failure(picked.reason)
            is GpxParseResult.Success -> {
                val pick = picked.value
                savedOrRefused { pick.result(if (pick.tracks.isEmpty()) emptyList() else persistTracks(pick.tracks)) }
            }
        }
    }

    /** Parses [bytes] off the main thread into the tracks long enough to be a hike. */
    suspend fun parseTracks(
        bytes: ByteArray,
        limits: GpxImportLimits = GpxImportLimits()
    ): GpxParseResult<List<GpxTrack>> = withContext(defaultDispatcher) {
        val parsed = GpxParser.parseAll(bytes, limits, clock.nowEpochMillis())
        val tracks = (parsed as? GpxParseResult.Success)?.value?.filter(GpxTrack::hasLine)
        when {
            parsed is GpxParseResult.Failure -> parsed
            tracks.isNullOrEmpty() -> GpxParseResult.Failure(GpxImportFailure.TOO_SHORT)
            else -> GpxParseResult.Success(tracks)
        }
    }

    private suspend fun persistTracks(tracks: List<PickedGpxTrack>): List<HikeSummary> = persistPrepared { baseCount ->
        tracks.mapIndexed { index, picked -> prepareRecord(picked.track, picked.title, baseCount + index) }
    }

    /**
     * A photograph restored from a hike archive whose original is already written to the photo store
     * under [id]; persisted with its hike in one transaction, so a row never outlives a failed import.
     */
    internal data class RestoredPhoto(
        val id: String,
        val pathExtension: String,
        val capturedAtEpochMillis: Long?,
        val coordinate: GeoCoordinate?,
        val importedAuthorName: String?,
        val license: HikePhotoLicense?
    )

    /**
     * Persists [track] like an import of its file and attaches [photos] beside its place-only photo markers.
     * A photo without a capture time takes the hike's date, the walk it is a picture of.
     */
    suspend fun persistRestoredTrack(
        track: GpxTrack,
        fileName: String?,
        photos: List<RestoredPhoto>,
        onCommitted: () -> Unit
    ): GpxImportResult = savedOrRefused {
        val hikes = persistPrepared(onCommitted) { baseCount ->
            val record = prepareRecord(track, HikeTitle.imported(track.name, fileName), baseCount)
            val restored = photos.map { photo -> photo.toEntity(record.hike.id, record.hike.dateEpochMillis) }
            listOf(record.copy(photos = restored + record.photos))
        }
        GpxImportResult.Success(hikes)
    }

    /**
     * Commits the prepared rows and calls [onCommitted] once they are durable. The commit runs
     * non-cancellable, so a caller cancelled mid-write still learns whether its rows landed.
     */
    private suspend fun persistPrepared(
        onCommitted: () -> Unit = {},
        prepare: (baseCount: Int) -> List<PreparedImportRecord>
    ): List<HikeSummary> = withContext(ioDispatcher) {
        val baseCount = hikeDao.getHikeCount()
        val prepared = withContext(defaultDispatcher) { prepare(baseCount) }
        // A Stop that won the gate keeps this file out; one that lost it waits for this write.
        if (!mayCommitGpxImport()) throw CancellationException("The import was stopped before it was kept")
        withContext(NonCancellable) { commitPrepared(prepared, onCommitted) }
        prepared.map { it.hike.toSummary(it.localState) }
    }

    private suspend fun commitPrepared(prepared: List<PreparedImportRecord>, onCommitted: () -> Unit) {
        database.withTransaction {
            for (record in prepared) {
                hikeDao.insertHikeWithRoute(record.hike, record.routeChunks)
                if (record.places.isNotEmpty()) {
                    trailPointDao.insertAll(record.places)
                }
                if (record.photos.isNotEmpty()) {
                    hikePhotoDao.insertAll(record.photos)
                }
            }
        }
        onCommitted()
        for (record in prepared) {
            localStateRepairer.upsertBestEffort(record.localState)
        }
    }

    internal data class DrawnTrailDraft(
        val title: String,
        val distanceMeters: Double,
        val route: List<RouteCoordinate>,
        val madeOnEpochMillis: Long,
        val places: List<TrailPoint> = emptyList(),
        val hikeId: HikeId = HikeId(UUID.randomUUID().toString())
    )

    private data class PreparedDrawnRecord(
        val hike: HikeEntity,
        val routeChunks: List<HikeRouteChunkEntity>,
        val localState: HikeLocalStateEntity,
        val places: List<TrailPointEntity>
    )

    /**
     * Writes each drawn trail with the places kept along it in one transaction, so a refused write
     * leaves neither the hike nor its places, and a save tried again makes one hike with each place
     * once rather than adding to a hike half written. A trail whose id is already in the library is
     * refused too: an insert would replace that hike and cascade away its walks, photos and places.
     */
    suspend fun persistDrawnTrails(trails: List<DrawnTrailDraft>): List<Hike> = withContext(ioDispatcher) {
        if (trails.isEmpty()) return@withContext emptyList()
        val baseCount = hikeDao.getHikeCount()
        val prepared = withContext(defaultDispatcher) {
            trails.mapIndexed { offset, trail -> prepareDrawnRecord(trail, baseCount + offset) }
        }
        database.withTransaction {
            for (record in prepared) {
                check(hikeDao.getHikeById(record.hike.id) == null) { "A drawn trail never replaces a hike" }
                hikeDao.insertHikeWithRoute(record.hike, record.routeChunks)
                if (record.places.isNotEmpty()) trailPointDao.insertAll(record.places)
            }
        }
        for (record in prepared) {
            localStateRepairer.upsertBestEffort(record.localState)
        }
        prepared.map { record -> record.hike.toDomain(record.routeChunks, record.places) }
    }

    suspend fun persistDrawnTrail(
        title: String,
        distanceMeters: Double,
        route: List<RouteCoordinate>,
        madeOnEpochMillis: Long,
        places: List<TrailPoint>,
        hikeId: HikeId
    ): Hike = persistDrawnTrails(
        listOf(DrawnTrailDraft(title, distanceMeters, route, madeOnEpochMillis, places, hikeId))
    ).single()

    /**
     * The places a drawn trail keeps, as rows of the new hike: each once
     * ([TrailPlaceHolding.holds]), with the id a place added on a hike's own
     * screen gets, so adding the same place there later finds it held.
     */
    private fun drawnPlaceEntities(hikeId: String, places: List<TrailPoint>, madeOnEpochMillis: Long) =
        buildList<TrailPoint> {
            for (place in places) {
                if (!TrailPlaceHolding.holds(place, this)) add(place)
            }
        }.mapIndexed { index, place ->
            val osm = place.osm
            place.copy(
                id = if (osm !=
                    null
                ) {
                    "$hikeId:osm-${osm.elementType}-${osm.elementId}"
                } else {
                    UUID.randomUUID().toString()
                },
                hikeId = HikeId(hikeId),
                name = BoundedText.boundedOrEmpty(place.name, TextBound.TITLE),
                note = BoundedText.boundedOrEmpty(place.note, TextBound.NOTES),
                createdAtEpochMillis = madeOnEpochMillis
            ).toEntity(hikeIdValue = hikeId, sortOrder = index)
        }

    private fun prepareDrawnRecord(trail: DrawnTrailDraft, tintIndex: Int): PreparedDrawnRecord {
        val hikeId = trail.hikeId.value
        val boundedTitle = HikeTitle.drawn(trail.title, trail.madeOnEpochMillis, titleWords)
        val stats = HikeRouteStatistics.from(trail.distanceMeters, trail.route)
        val entity = HikeEntity(
            id = hikeId,
            title = boundedTitle,
            customName = null,
            distanceMeters = trail.distanceMeters,
            durationSeconds = null,
            dateEpochMillis = trail.madeOnEpochMillis,
            tintHex = RouteTint.forIndex(tintIndex),
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            routeLinePatternId = RouteLinePattern.Default.id,
            routeBorderHex = RouteBorder.NONE_HEX,
            isRecording = false,
            autoFollowEnabled = true,
            trackDescription = null,
            author = null,
            keywords = null,
            routePointCount = trail.route.size,
            rawRoutePointCount = 0
        )
        val chunks = RouteBlobCodec.encodeChunked(trail.route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = hikeId, chunkIndex = index, chunkBlob = blob)
        }
        val local = HikeLocalStateEntity(
            hikeId = hikeId,
            listOrder = null,
            climbMeters = stats.elevationGainMeters,
            descentMeters = stats.elevationLossMeters,
            elevationRouteRevision = RouteElevationRevision.of(trail.route),
            ownsRecordingDraft = false,
            autoSavedTileKeysJson = "[]"
        )
        val places = drawnPlaceEntities(hikeId, trail.places, trail.madeOnEpochMillis)
        return PreparedDrawnRecord(hike = entity, routeChunks = chunks, localState = local, places = places)
    }

    /**
     * Keeps a hike someone shared by link as [hikeId], dated [dateEpochMillis], with its own tint,
     * its pauses as pauses, its places, and the sender's duration. Its line keeps no times, as a
     * GPX file without them is kept, because the document has no time of day
     * ([SharedHike.savedDateEpochMillis]); so the copy is never counted in Totals or matched to
     * photos by the clock. Answers `null`, with nothing written, when a hike with [hikeId] is
     * already in the library: the check and the write are one transaction, so two quick taps
     * never make two copies, and an insert never replaces (and so never cascades away) a hike
     * that is there.
     */
    suspend fun persistSharedHike(hike: SharedHike, hikeId: String, dateEpochMillis: Long): Hike? =
        withContext(ioDispatcher) {
            val record = withContext(defaultDispatcher) {
                val route = hike.route
                val track = GpxTrack(
                    name = hike.title,
                    trackDescription = hike.notes,
                    author = hike.sharedBy,
                    keywords = null,
                    startTimeEpochMillis = dateEpochMillis,
                    route = route,
                    distanceMeters = RouteGeometry.routeLengthMeters(route),
                    places = hike.places.map { place ->
                        GpxWaypoint(
                            coordinate = place.coordinate,
                            name = place.name,
                            symbol = place.symbol?.rawValue,
                            note = place.note.orEmpty()
                        )
                    }
                )
                prepareRecord(
                    track,
                    hike.title,
                    tintIndex = 0,
                    hikeId = hikeId,
                    tintHex = hike.tintHex,
                    sentDurationSeconds = hike.figures.durationSeconds
                )
            }
            val written = withContext(NonCancellable) {
                routeCommits.insertRoute(database, HikeId(hikeId), hike.route) {
                    if (hikeDao.getHikeById(hikeId) != null) {
                        false
                    } else {
                        hikeDao.insertHikeWithRoute(record.hike, record.routeChunks)
                        if (record.places.isNotEmpty()) trailPointDao.insertAll(record.places)
                        true
                    }
                }
            }
            if (written) {
                localStateRepairer.upsertBestEffort(record.localState)
                record.hike.toDomain(record.routeChunks, record.places)
            } else {
                null
            }
        }

    private fun prepareRecord(
        track: GpxTrack,
        importedTitle: String,
        tintIndex: Int,
        hikeId: String = UUID.randomUUID().toString(),
        tintHex: String = RouteTint.forIndex(tintIndex),
        sentDurationSeconds: Double? = null
    ): PreparedImportRecord {
        val title = importedTitle.ifBlank { titleWords.importedHike() }
        val stats = HikeRouteStatistics.from(track.distanceMeters, track.route)
        val dateMillis = track.startTimeEpochMillis ?: clock.now().toEpochMilli()
        val hikeEntity = HikeEntity(
            id = hikeId,
            title = title,
            customName = null,
            distanceMeters = track.distanceMeters,
            durationSeconds = stats.durationSeconds ?: sentDurationSeconds,
            dateEpochMillis = dateMillis,
            tintHex = tintHex,
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            routeLinePatternId = RouteLinePattern.Default.id,
            routeBorderHex = RouteBorder.NONE_HEX,
            isRecording = false,
            autoFollowEnabled = true,
            trackDescription = track.trackDescription,
            author = track.author,
            keywords = track.keywords,
            routePointCount = track.route.size,
            rawRoutePointCount = 0
        )
        val routeChunks = RouteBlobCodec.encodeChunked(track.route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = hikeId, chunkIndex = index, chunkBlob = blob)
        }
        val placeEntities = buildPlaceEntities(hikeId, dateMillis, track)
        val photoEntities = buildPhotoEntities(hikeId, dateMillis, track)
        val localEntity = HikeLocalStateEntity(
            hikeId = hikeId,
            listOrder = null,
            climbMeters = stats.elevationGainMeters,
            descentMeters = stats.elevationLossMeters,
            elevationRouteRevision = RouteElevationRevision.of(track.route),
            ownsRecordingDraft = false,
            autoSavedTileKeysJson = "[]"
        )
        return PreparedImportRecord(hikeEntity, routeChunks, placeEntities, photoEntities, localEntity)
    }

    private fun buildPlaceEntities(hikeId: String, dateMillis: Long, track: GpxTrack): List<TrailPointEntity> =
        track.places.mapIndexed { idx, wpt ->
            TrailPointEntity(
                id = UUID.randomUUID().toString(),
                hikeId = hikeId,
                latitude = wpt.coordinate.latitude,
                longitude = wpt.coordinate.longitude,
                elevationMeters = wpt.elevationMeters,
                name = wpt.name,
                symbol = wpt.symbol,
                note = wpt.note,
                sortOrder = idx,
                osmElementType = wpt.osm?.elementType.orEmpty(),
                osmElementId = wpt.osm?.elementId ?: 0L,
                osmFactsJson = "[]",
                osmWikidata = wpt.osm?.wikidata,
                createdAtEpochMillis = dateMillis + idx.toLong()
            )
        }

    private fun buildPhotoEntities(hikeId: String, dateMillis: Long, track: GpxTrack): List<HikePhotoEntity> =
        track.photos.map { wpt ->
            HikePhotoEntity(
                id = UUID.randomUUID().toString(),
                hikeId = hikeId,
                capturedAtEpochMillis = wpt.capturedAtEpochMillis ?: dateMillis,
                latitude = wpt.coordinate.latitude,
                longitude = wpt.coordinate.longitude,
                importedAuthorName = wpt.authorName,
                isPlaceOnly = true
            )
        }

    private fun RestoredPhoto.toEntity(hikeId: String, hikeDateMillis: Long) = HikePhotoEntity(
        id = id,
        hikeId = hikeId,
        capturedAtEpochMillis = capturedAtEpochMillis ?: hikeDateMillis,
        pathExtension = pathExtension,
        latitude = coordinate?.latitude,
        longitude = coordinate?.longitude,
        importedAuthorName = importedAuthorName,
        licenseJson = license?.let { Json.encodeToString(it) }
    )

    private data class PreparedImportRecord(
        val hike: HikeEntity,
        val routeChunks: List<HikeRouteChunkEntity>,
        val places: List<TrailPointEntity>,
        val photos: List<HikePhotoEntity>,
        val localState: HikeLocalStateEntity
    )
}

/** What [save] answers, or [GpxImportFailure.NOT_SAVED] when the database refuses its one transaction. */
private suspend fun savedOrRefused(save: suspend () -> GpxImportResult): GpxImportResult = try {
    save()
} catch (_: SQLException) {
    GpxImportResult.Failure(GpxImportFailure.NOT_SAVED)
}
