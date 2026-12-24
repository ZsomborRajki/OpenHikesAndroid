package app.openhikes.core.testing.android

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.HikeTitleEdit
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.gpx.GpxTrackPicker
import app.openhikes.core.common.gpx.PickedGpxTrack
import app.openhikes.core.common.photos.HikePhotoArchiveBuilder
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.data.HikeArchiveSavePlan
import app.openhikes.core.data.HikeExportSnapshotExpiredException
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PreparedGpxSave
import app.openhikes.core.data.PreparedShareFile
import app.openhikes.core.data.mayCommitGpxImport
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityPhotoCopyResult
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.ExportedHikeArchive
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeElevationFill
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLocalState
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.HikeTrailBreakdowns
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.LibraryFootprint
import app.openhikes.core.model.LibraryHikeFacts
import app.openhikes.core.model.LibraryHistory
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.LibraryTotals
import app.openhikes.core.model.LibraryWalkFacts
import app.openhikes.core.model.PickedPhotoMetadata
import app.openhikes.core.model.PickedPhotoPlacement
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteEditSources
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.TrailPlaceHolding
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.climb
import app.openhikes.core.model.highestMeters
import app.openhikes.core.model.isSameLineAs
import app.openhikes.core.model.lacksHeightsOf
import app.openhikes.core.model.withHeightsOf
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.TestPhotoCreditWording
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory [HikeRepository] fake for deterministic ViewModel, Compose screen, and shell tests.
 */
@Suppress("TooManyFunctions", "LargeClass")
class FakeHikeRepository(initialHikes: List<Hike> = emptyList()) : HikeRepository {
    private val hikesState = MutableStateFlow(initialHikes)
    private val localStateMap = MutableStateFlow<Map<HikeId, HikeLocalState>>(emptyMap())
    private val walksState = MutableStateFlow<List<HikeWalk>>(emptyList())
    private val openWalksByHike = MutableStateFlow<Map<HikeId, TrailWalkRecord>>(emptyMap())
    private val totalsRevisionCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val uriPayloads = HashMap<String, Pair<String?, ByteArray>>()
    private val originalRoutesByHike = HashMap<HikeId, List<RouteCoordinate>>()
    private val rawRoutesByHike = HashMap<HikeId, List<RouteCoordinate>>()
    private val routeEditsByHike = HashMap<HikeId, RouteEdit>().apply {
        initialHikes.forEach { hike -> hike.routeEdit?.let { put(hike.id, it) } }
    }
    private val photoBytesById = HashMap<String, ByteArray>()
    private val pickedPhotoUriPayloads = HashMap<String, Pair<String?, ByteArray>>()

    var nextImportFailure: GpxImportFailure? = null
    var nextRenameFailure: Throwable? = null
    var nextStyleFailure: Throwable? = null
    var nextRouteEditRefusal: RouteEditRefusal? = null
    var nextDeleteFailure: Throwable? = null
    var nextExportFailure: Throwable? = null
    var nextFinalizeFailure: Throwable? = null
    var nextDrawnTrailSaveFailure: Throwable? = null

    /** The Commons photos the last drawn trail save was asked to copy onto its hike. */
    var drawnTrailCommonsPhotos: List<CommonsTrailPhoto> = emptyList()
        private set

    /** Holds a drawn trail's save once its hike is in the library, as while its photos are still copied. */
    var drawnTrailSaveGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Whether every one of [drawnTrailCommonsPhotos] still had its staged file when the save was asked. */
    var drawnTrailCommonsPhotoFilesPresent: Boolean = false
        private set

    /** Fails the next [saveSharedHike] with this, once. */
    var nextSharedHikeSaveFailure: Throwable? = null

    /** Fails the next [saveWatchWalk] with this, once. */
    var nextWatchWalkSaveFailure: Throwable? = null

    /** How many times [saveWatchWalk] wrote a hike, so a test can tell a walk was stored once. */
    var watchWalkSaveCount: Int = 0
        private set
    var nextWalkPersistFailure: Throwable? = null
    var nextWalkFinishFailure: Throwable? = null
    var nextPlaceSaveFailure: Throwable? = null
    var nextPhotoSaveFailure: Throwable? = null

    /** Holds every camera or picked photo byte save until completed, like a slow disk. */
    var photoSaveGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var nextPhotoRemoveFailure: Throwable? = null
    var nextTotalsFailure: Throwable? = null
    var nextOrderFailure: Throwable? = null
    var nextElevationFillFailure: Throwable? = null

    /** Returned, once, as the next Follow write's failed result. */
    var nextAutoFollowFailure: Throwable? = null

    /** Thrown, once, by the next Follow write, as a Room error escaping the repository would be. */
    var nextAutoFollowException: Exception? = null

    /** Holds Follow writes until completed, like a slow disk. */
    var autoFollowGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var saveOrderGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** A deletion is done at once, and its reply held until completed, like a busy database. */
    var deleteReply: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Holds every GPX file read through a URI until completed, like a slow document provider. */
    var importGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Holds the write of an import's hikes, once begun, until completed: a write a Stop lands during. */
    var commitHold: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Holds the GPX file at one URI until its gate is completed, like one slow cloud file. */
    val importGatesByUri = HashMap<String, kotlinx.coroutines.CompletableDeferred<Unit>>()

    /** Every URI a GPX import started to read, in order. */
    val importedUris: List<String>
        get() = importedUriLog.toList()
    private val importedUriLog = mutableListOf<String>()

    /** Holds every route edit write (apply, revert, checks looked) until completed, like a slow disk. */
    var routeEditGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var validateElevationCalls: Int = 0
        private set
    var simulatedPhotoStorageBytes: Long? = null
    var seededFixtureBytes: Pair<String, ByteArray>? = null
    var lastExportedUri: Pair<String, String>? = null
        private set
    var lastExportedArchiveUri: Pair<String, ByteArray>? = null
        private set
    var exportHikeArchiveCalls: Int = 0
        private set
    var exportHikeArchiveToUriCalls: Int = 0
        private set
    var reclaimOrphanedPhotosCalls: Int = 0
        private set
    val mirroredCameraPhotoIds: MutableList<String> = mutableListOf()

    fun putPhotoBytesForTest(photoId: String, bytes: ByteArray) {
        photoBytesById[photoId] = bytes
    }

    fun registerPickedPhotoUriForTest(uriString: String, bytes: ByteArray, assetId: String? = null) {
        pickedPhotoUriPayloads[uriString] = assetId to bytes
    }

    /** Puts [hike] back under its own id, as restoring a library backup does. */
    fun restoreHikeForTest(hike: Hike) {
        hikesState.update { list -> list.filterNot { it.id == hike.id } + hike }
    }

    override val hikes: Flow<List<HikeSummary>> = combine(
        hikesState,
        localStateMap,
        walksState
    ) { list, local, walks ->
        val walkCounts = walks.groupingBy { it.hikeId }.eachCount()
        list.filterNot { it.isRecording }
            .sortedByDescending { it.dateEpochMillis }
            .map { hike ->
                val state = local[hike.id]
                hike.toSummary(
                    climbMeters = state?.climbMeters,
                    descentMeters = state?.descentMeters,
                    listOrder = state?.listOrder,
                    walkCount = walkCounts[hike.id] ?: 0
                )
            }
    }

    fun setLocalStateForTest(localState: HikeLocalState) {
        localStateMap.update { it + (localState.hikeId to localState) }
    }

    override val libraryLines: Flow<List<LibraryLine>> = hikesState.map { list ->
        list.filterNot { it.isRecording }
            .sortedByDescending { it.dateEpochMillis }
            .mapNotNull { hike ->
                val runs = LibraryLineOutline.runs(hike.route)
                if (runs.isEmpty()) {
                    null
                } else {
                    LibraryLine(
                        hikeId = hike.id,
                        tintHex = hike.tintHex,
                        runs = runs,
                        routeBorderHex = hike.routeBorderHex,
                        routeWidthDp = hike.routeWidthDp,
                        linePattern = hike.linePattern
                    )
                }
            }
    }

    override val totalsInvalidation: Flow<Long> = combine(hikesState, walksState) { _, _ ->
        totalsRevisionCounter.incrementAndGet()
    }

    /** As the store's: a hike's name, color or flags change no outing, so they emit nothing. */
    override val libraryOutingsInvalidation: Flow<Long> = combine(
        hikesState.map { hikes -> hikes.filterNot { it.isRecording }.map(::outingKey) }.distinctUntilChanged(),
        walksState
    ) { _, _ ->
        totalsRevisionCounter.incrementAndGet()
    }

    /** What a finished hike's outing is read from, as the store reads it. */
    private fun outingKey(hike: Hike): List<Any?> =
        listOf(hike.id, hike.dateEpochMillis, hike.distanceMeters, hike.importedFromListingId, hike.route)

    fun registerUriPayload(uriString: String, bytes: ByteArray, fileName: String? = null) {
        uriPayloads[uriString] = fileName to bytes
    }

    fun seedWalkForTest(walk: HikeWalk) {
        walksState.update { list -> list.filterNot { it.id == walk.id } + walk }
    }

    fun seedOpenWalkForTest(record: TrailWalkRecord) {
        openWalksByHike.update { it + (HikeId(record.hikeId) to record) }
    }

    override fun observeHike(hikeId: HikeId): Flow<Hike?> =
        hikesState.map { list -> list.firstOrNull { it.id == hikeId } }

    override fun observeMapRoute(hikeId: HikeId): Flow<HikeMapRoute?> = hikesState.map { list ->
        list.firstOrNull { it.id == hikeId && !it.isRecording && it.route.isNotEmpty() }?.let { hike ->
            HikeMapRoute(
                hikeId = hike.id,
                route = hike.route,
                tintHex = hike.tintHex,
                routeBorderHex = hike.routeBorderHex,
                routeWidthDp = hike.routeWidthDp,
                linePattern = hike.linePattern
            )
        }
    }.distinctUntilChanged()

    override fun observeLocalState(hikeId: HikeId): Flow<HikeLocalState?> = localStateMap.map { map -> map[hikeId] }

    override fun observeWalks(hikeId: HikeId): Flow<List<HikeWalk>> = walksState.map { list ->
        list.filter { it.hikeId == hikeId }.sortedByDescending { it.startedAtEpochMillis }
    }

    override fun observeWalk(walkId: String): Flow<HikeWalk?> =
        walksState.map { list -> list.firstOrNull { it.id == walkId } }

    override suspend fun importGpxBytes(
        bytes: ByteArray,
        fileName: String?,
        chooser: GpxTrackChooser
    ): GpxImportResult {
        val failure = nextImportFailure?.also { nextImportFailure = null }
        val picked = if (failure != null) {
            GpxParseResult.Failure(failure)
        } else {
            when (val parse = GpxParser.parseContentsForImport(bytes, IMPORT_NOW_EPOCH_MILLIS)) {
                is GpxParseResult.Failure -> parse
                is GpxParseResult.Success -> GpxTrackPicker.pick(parse.value, fileName, chooser, EnglishHikeTitleWords)
            }
        }
        return when (picked) {
            is GpxParseResult.Failure -> GpxImportResult.Failure(picked.reason)
            is GpxParseResult.Success -> {
                val pick = picked.value
                pick.result(if (pick.tracks.isEmpty()) emptyList() else commitTracks(pick.tracks))
            }
        }
    }

    /** Writes like the real store: only past an open [GpxImportCommitGate], then non-cancellable. */
    private suspend fun commitTracks(tracks: List<PickedGpxTrack>): List<HikeSummary> {
        if (!mayCommitGpxImport()) throw kotlinx.coroutines.CancellationException("The import was stopped")
        return kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            commitHold?.await()
            saveTracks(tracks)
        }
    }

    private fun saveTracks(tracks: List<PickedGpxTrack>): List<HikeSummary> {
        val baseIndex = hikesState.value.size
        val imported = tracks.mapIndexed { index, picked ->
            buildFakeImportedHike(picked.track, picked.title, baseIndex + index)
        }
        hikesState.update { current -> imported + current }
        return imported.map { hike ->
            val state = localStateMap.value[hike.id]
            hike.toSummary(state?.climbMeters, state?.descentMeters)
        }
    }

    private fun buildFakeImportedHike(
        track: app.openhikes.core.model.GpxTrack,
        importedTitle: String,
        tintIndex: Int
    ): Hike {
        val id = HikeId(UUID.randomUUID().toString())
        val title = importedTitle.ifBlank { EnglishHikeTitleWords.importedHike() }
        val stats = HikeRouteStatistics.from(track.distanceMeters, track.route)
        val hike = Hike(
            id = id,
            title = title,
            distanceMeters = track.distanceMeters,
            durationSeconds = stats.durationSeconds,
            dateEpochMillis = track.startTimeEpochMillis ?: 0L,
            tintHex = RouteTint.forIndex(tintIndex),
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            linePattern = RouteLinePattern.Default,
            routeBorderHex = RouteBorder.NONE_HEX,
            trackDescription = track.trackDescription,
            author = track.author,
            keywords = track.keywords,
            route = track.route,
            places = track.places.mapIndexed { idx, wpt ->
                TrailPoint(
                    id = "${id.value}-wpt-$idx",
                    hikeId = id,
                    coordinate = wpt.coordinate,
                    elevationMeters = wpt.elevationMeters,
                    name = wpt.name,
                    symbol = wpt.symbol,
                    note = wpt.note,
                    osm = wpt.osm
                )
            },
            photos = track.photos.mapIndexed { idx, photoWpt ->
                HikePhoto(
                    id = "${id.value}-photo-$idx",
                    hikeId = id,
                    capturedAtEpochMillis = photoWpt.capturedAtEpochMillis ?: track.startTimeEpochMillis ?: 0L,
                    coordinate = photoWpt.coordinate,
                    importedAuthorName = photoWpt.authorName,
                    isPlaceOnly = true
                )
            }
        )
        localStateMap.update { current ->
            current + (
                id to HikeLocalState(
                    hikeId = id,
                    climbMeters = stats.elevationGainMeters,
                    descentMeters = stats.elevationLossMeters
                )
                )
        }
        return hike
    }

    override suspend fun importGpxUri(uriString: String, chooser: GpxTrackChooser): GpxImportResult {
        importedUriLog += uriString
        importGate?.await()
        importGatesByUri[uriString]?.await()
        val (fileName, bytes) = uriPayloads[uriString]
            ?: return GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
        return importGpxBytes(bytes, fileName, chooser)
    }

    override suspend fun documentDisplayName(uriString: String): String? = uriPayloads[uriString]?.first

    override suspend fun importIncomingGpxUri(
        uriString: String,
        requireGpxFileName: Boolean,
        chooser: GpxTrackChooser
    ): GpxImportResult {
        val fileName = uriPayloads[uriString]?.first
        return if (requireGpxFileName && fileName?.endsWith(".gpx", ignoreCase = true) != true) {
            GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
        } else {
            importGpxUri(uriString, chooser)
        }
    }

    override suspend fun exportHike(hikeId: HikeId): Result<ExportedGpx> {
        val failure = nextExportFailure?.also { nextExportFailure = null }
        val hike = if (failure == null) hikesState.value.firstOrNull { it.id == hikeId } else null
        return when {
            failure != null -> Result.failure(failure)
            hike != null -> Result.success(GpxExporter.export(hike))
            else -> Result.failure(NoSuchElementException("Hike not found"))
        }
    }

    override suspend fun exportHikeToUri(hikeId: HikeId, uriString: String): Result<Unit> {
        val exported = exportHike(hikeId).getOrElse { return Result.failure(it) }
        lastExportedUri = uriString to exported.xml
        return Result.success(Unit)
    }

    var gpxExportsExceedImportLimits = false
    val preparedGpxSaves = mutableMapOf<String, ExportedGpx>()
    var preparedGpxSaveCalls = 0
        private set
    var gpxSaveWrites = 0
        private set
    val emptyExportDocumentCleanupRequests = mutableListOf<String>()

    override suspend fun prepareGpxSave(hikeId: HikeId, requestId: String): Result<PreparedGpxSave> {
        preparedGpxSaveCalls += 1
        return exportHike(hikeId).map { exported ->
            preparedGpxSaves[requestId] = exported
            PreparedGpxSave(exported.fileName, gpxExportsExceedImportLimits)
        }
    }

    override suspend fun writePreparedGpxSave(requestId: String, uriString: String): Result<Unit> {
        gpxSaveWrites += 1
        val exported = preparedGpxSaves.remove(requestId)
        if (exported == null) {
            deleteEmptyExportDocument(uriString)
            return Result.failure(HikeExportSnapshotExpiredException())
        }
        lastExportedUri = uriString to exported.xml
        return Result.success(Unit)
    }

    override suspend fun discardPreparedGpxSave(requestId: String) {
        preparedGpxSaves.remove(requestId)
    }

    override suspend fun deleteEmptyExportDocument(uriString: String) {
        emptyExportDocumentCleanupRequests += uriString
    }

    override suspend fun renameHike(hikeId: HikeId, draftTitle: String): Result<Unit> {
        nextRenameFailure?.let {
            nextRenameFailure = null
            return Result.failure(it)
        }
        var found = false
        hikesState.update { list ->
            list.map { hike ->
                if (hike.id == hikeId) {
                    found = true
                    when (val edit = HikeTitleEdit.of(draftTitle, hike.displayTitle)) {
                        HikeTitleEdit.Unchanged -> hike
                        is HikeTitleEdit.Renamed -> hike.copy(customName = edit.customName)
                    }
                } else {
                    hike
                }
            }
        }
        return if (found) Result.success(Unit) else Result.failure(NoSuchElementException("Hike not found"))
    }

    override suspend fun updateRouteStyle(hikeId: HikeId, style: RouteStyleUpdate): Result<Unit> {
        nextStyleFailure?.let {
            nextStyleFailure = null
            return Result.failure(it)
        }
        var found = false
        hikesState.update { list ->
            list.map { hike ->
                if (hike.id == hikeId) {
                    found = true
                    hike.copy(
                        tintHex = style.tintHex,
                        routeBorderHex = style.routeBorderHex,
                        routeWidthDp = style.clampedWidthDp,
                        linePattern = style.linePattern
                    )
                } else {
                    hike
                }
            }
        }
        return if (found) Result.success(Unit) else Result.failure(NoSuchElementException("Hike not found"))
    }

    override suspend fun saveTrailBreakdowns(
        hikeId: HikeId,
        expectedRouteRevision: String,
        breakdowns: HikeTrailBreakdowns
    ): Result<Boolean> {
        if (breakdowns.isEmpty) return Result.success(false)
        var updated = false
        hikesState.update { list ->
            list.map { hike ->
                if (hike.id == hikeId && TrailWalkRecord.routeRevision(hike.route) == expectedRouteRevision) {
                    updated = true
                    hike.copy(
                        surfaceMetersByCategory = breakdowns.surface?.toStoredMeters() ?: hike.surfaceMetersByCategory,
                        difficultyMetersByGrade = breakdowns.difficulty?.toStoredMeters()
                            ?: hike.difficultyMetersByGrade
                    )
                } else {
                    hike
                }
            }
        }
        return Result.success(updated)
    }

    override suspend fun fillHikeElevation(hikeId: HikeId, samples: RouteHeightSamples): Result<Boolean> {
        val injectedFailure = nextElevationFillFailure
        if (injectedFailure != null) {
            nextElevationFillFailure = null
            return Result.failure(injectedFailure)
        }
        var filledRoute: List<RouteCoordinate>? = null
        var distanceMeters = 0.0
        hikesState.update { list ->
            list.map { hike ->
                if (canApplyElevationFill(hike, hikeId, samples)) {
                    val next = samples.interpolating(hike.route)
                    if (!HikeElevationFill.needsHeights(next)) {
                        filledRoute = next
                        distanceMeters = hike.distanceMeters
                        hike.copy(route = next)
                    } else {
                        hike
                    }
                } else {
                    hike
                }
            }
        }
        val applied = filledRoute
        if (applied != null) {
            val stats = HikeRouteStatistics.from(distanceMeters, applied)
            localStateMap.update { map ->
                val current = map[hikeId] ?: HikeLocalState(hikeId = hikeId)
                map + (
                    hikeId to current.copy(
                        climbMeters = stats.elevationGainMeters,
                        descentMeters = stats.elevationLossMeters,
                        elevationRouteRevision = RouteElevationRevision.of(applied)
                    )
                    )
            }
        }
        return Result.success(applied != null)
    }

    private fun canApplyElevationFill(hike: Hike, hikeId: HikeId, samples: RouteHeightSamples): Boolean =
        hike.id == hikeId && HikeElevationFill.canFill(hike) && samples.describes(hike.route)

    /** Puts [route] in place of the hike's line, as a writer other than the screen under test would. */
    fun replaceRouteForTest(hikeId: HikeId, route: List<RouteCoordinate>) {
        hikesState.update { list -> list.map { if (it.id == hikeId) it.copy(route = route) else it } }
    }

    fun seedRawRouteForTest(hikeId: HikeId, rawRoute: List<RouteCoordinate>) {
        rawRoutesByHike[hikeId] = rawRoute
    }

    fun seedRouteEditForTest(hikeId: HikeId, edit: RouteEdit, rawRoute: List<RouteCoordinate> = emptyList()) {
        routeEditsByHike[hikeId] = edit
        if (rawRoute.isNotEmpty()) rawRoutesByHike[hikeId] = rawRoute
        hikesState.update { list -> list.map { if (it.id == hikeId) it.copy(routeEdit = edit) else it } }
    }

    override suspend fun loadRouteEditSources(hikeId: HikeId): RouteEditSources? {
        val hike = hikesState.value.firstOrNull { it.id == hikeId } ?: return null
        val edit = routeEditsByHike[hikeId] ?: hike.routeEdit
        val current = hike.route
        val raw = rawRoutesByHike[hikeId].orEmpty()
        val unedited = RouteEditSources(current = current, distanceMeters = hike.distanceMeters)
        return when {
            edit == null -> unedited
            !edit.describes(current) -> unedited.copy(edit = edit.rebased)
            edit.original == null -> unedited.copy(raw = raw, edit = edit)
            else -> {
                val original = originalRoutesByHike[hikeId].orEmpty()
                unedited.copy(
                    saved = if (original.size > 1) original else current,
                    raw = raw,
                    edit = edit,
                    isMissingOriginal = original.size <= 1
                )
            }
        }
    }

    override suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        edited: EditedLine
    ): RouteEditOutcome {
        routeEditGate?.await()
        val forcedRefusal = nextRouteEditRefusal?.also { nextRouteEditRefusal = null }
        val hike = hikesState.value.firstOrNull { it.id == hikeId }
        return when {
            forcedRefusal != null -> RouteEditOutcome.Refused(forcedRefusal)
            hike == null || !expectedCurrentRoute.isSameLineAs(hike.route) -> RouteEditOutcome.Refused(
                RouteEditRefusal.LINE_CHANGED
            )
            else -> {
                val stored = loadRouteEditSources(hikeId)?.takeIf { edited.lacksHeightsOf(hike.route) }
                commitFakeRouteEdit(hikeId, hike, stored?.let(edited::withHeightsOf) ?: edited)
            }
        }
    }

    private fun commitFakeRouteEdit(hikeId: HikeId, hike: Hike, edited: EditedLine): RouteEditOutcome {
        val stored = routeEditsByHike[hikeId]
        val baseEdit = when {
            stored == null -> RouteEdit()
            !stored.describes(hike.route) -> stored.rebased
            else -> stored
        }
        val recordedWalk = walksState.value
            .firstOrNull { it.hikeId == hikeId && it.endReason == TrailWalkEndReason.RECORDED }
        val original = baseEdit.original ?: RouteEdit.Original(
            distanceMeters = hike.distanceMeters,
            dateEpochMillis = hike.dateEpochMillis,
            durationSeconds = hike.durationSeconds,
            recordedWalk = recordedWalk?.let { RouteEdit.RecordedWalk.from(it) },
            notOnFoot = baseEdit.notOnFoot
        ).also { originalRoutesByHike[hikeId] = hike.route }
        val nextEdit = buildNextRouteEdit(baseEdit, original, edited)
        routeEditsByHike[hikeId] = nextEdit
        applyEditedHikeState(hikeId, hike, original, edited, nextEdit)
        if (recordedWalk != null) {
            applyEditedRecordedWalk(recordedWalk, original, edited)
        }
        return RouteEditOutcome.Saved(edited.route)
    }

    private fun buildNextRouteEdit(baseEdit: RouteEdit, original: RouteEdit.Original, edited: EditedLine): RouteEdit =
        baseEdit.copy(
            original = original,
            assembly = edited.assembly ?: baseEdit.assembly,
            trimStartMeters = edited.cuts.range?.start,
            trimEndMeters = edited.cuts.range?.endInclusive,
            trimEndPauses = if (edited.cuts.range == null || edited.cuts.takingOff.isEmpty) {
                null
            } else {
                edited.cuts.takingOff.rawValue
            },
            steps = edited.steps,
            notOnFoot = edited.notOnFoot,
            lineRevision = edited.revision
        )

    private fun applyEditedHikeState(
        hikeId: HikeId,
        hike: Hike,
        original: RouteEdit.Original,
        edited: EditedLine,
        nextEdit: RouteEdit
    ) {
        val newDistance = max(0.0, min(edited.lengthMeters, hike.distanceMeters - edited.removedMeters))
        val newStats = HikeRouteStatistics.from(newDistance, edited.route)
        val updatedDuration = newStats.durationSeconds
            ?: hike.durationSeconds?.let { prior -> max(0.0, prior - edited.removedSeconds).takeIf { it > 0.0 } }
        val newDate = when (val s = edited.start) {
            EditedLine.ClockEnd.Unchanged -> hike.dateEpochMillis
            is EditedLine.ClockEnd.Cut -> s.epochMillis
            EditedLine.ClockEnd.Uncut -> original.dateEpochMillis
        }
        hikesState.update { list ->
            list.map { item ->
                if (item.id == hikeId) {
                    item.copy(
                        distanceMeters = newDistance,
                        durationSeconds = updatedDuration,
                        dateEpochMillis = newDate,
                        route = edited.route,
                        surfaceMetersByCategory = emptyMap(),
                        difficultyMetersByGrade = emptyMap(),
                        routeEdit = nextEdit.takeUnless { it.isEmpty }
                    )
                } else {
                    item
                }
            }
        }
    }

    private fun applyEditedRecordedWalk(recordedWalk: HikeWalk, original: RouteEdit.Original, edited: EditedLine) {
        val savedWalk = original.recordedWalk
        val startMillis = when (val s = edited.start) {
            EditedLine.ClockEnd.Unchanged -> recordedWalk.startedAtEpochMillis
            is EditedLine.ClockEnd.Cut -> s.epochMillis
            EditedLine.ClockEnd.Uncut -> savedWalk?.startedAtEpochMillis ?: recordedWalk.startedAtEpochMillis
        }
        val endMillis = when (val e = edited.end) {
            EditedLine.ClockEnd.Unchanged -> recordedWalk.endedAtEpochMillis
            is EditedLine.ClockEnd.Cut -> e.epochMillis
            EditedLine.ClockEnd.Uncut -> savedWalk?.endedAtEpochMillis ?: recordedWalk.endedAtEpochMillis
        }
        walksState.update { list ->
            list.map { walk ->
                if (walk.id == recordedWalk.id) {
                    walk.copy(
                        startedAtEpochMillis = startMillis,
                        endedAtEpochMillis = max(startMillis, endMillis),
                        distanceMeters = edited.lengthMeters,
                        durationSeconds = max(0.0, walk.durationSeconds - edited.removedSeconds),
                        coveredIntervals = listOf(0.0, edited.lengthMeters),
                        furthestDistanceMeters = edited.lengthMeters,
                        routeDistanceMeters = edited.lengthMeters,
                        routeRevision = edited.revision
                    )
                } else {
                    walk
                }
            }
        }
    }

    override suspend fun revertRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>
    ): RouteEditOutcome {
        routeEditGate?.await()
        val forcedRefusal = nextRouteEditRefusal?.also { nextRouteEditRefusal = null }
        val hike = hikesState.value.firstOrNull { it.id == hikeId }
        val original = routeEditsByHike[hikeId]?.original
        val originalRoute = originalRoutesByHike[hikeId]
        return when {
            forcedRefusal != null -> RouteEditOutcome.Refused(forcedRefusal)
            hike == null || !expectedCurrentRoute.isSameLineAs(hike.route) -> RouteEditOutcome.Refused(
                RouteEditRefusal.LINE_CHANGED
            )
            original == null || originalRoute == null -> RouteEditOutcome.Refused(RouteEditRefusal.NO_ORIGINAL)
            else -> {
                originalRoutesByHike.remove(hikeId)
                val previousEdit = routeEditsByHike[hikeId]
                val restoredEdit = RouteEdit(
                    assembly = previousEdit?.assembly?.asSaved,
                    notOnFoot = original.notOnFoot?.copy(isChecked = true),
                    lineRevision = TrailWalkRecord.routeRevision(originalRoute)
                )
                val persistedEdit = restoredEdit.takeUnless { it.isEmpty }
                if (persistedEdit == null) routeEditsByHike.remove(hikeId) else routeEditsByHike[hikeId] = persistedEdit
                restoreRevertedHikeAndWalk(hikeId, original, originalRoute, persistedEdit)
                RouteEditOutcome.Saved(originalRoute)
            }
        }
    }

    override suspend fun markRouteChecksLooked(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        expectedEdit: RouteEdit
    ): RouteEditOutcome {
        routeEditGate?.await()
        val forcedRefusal = nextRouteEditRefusal?.also { nextRouteEditRefusal = null }
        val hike = hikesState.value.firstOrNull { it.id == hikeId }
        val stored = routeEditsByHike[hikeId] ?: hike?.routeEdit
        return when {
            forcedRefusal != null -> RouteEditOutcome.Refused(forcedRefusal)
            hike == null || !expectedCurrentRoute.isSameLineAs(hike.route) || stored != expectedEdit ->
                RouteEditOutcome.Refused(RouteEditRefusal.LINE_CHANGED)
            else -> {
                val looked = stored.looked
                routeEditsByHike[hikeId] = looked
                hikesState.update { list -> list.map { if (it.id == hikeId) it.copy(routeEdit = looked) else it } }
                RouteEditOutcome.Saved(hike.route)
            }
        }
    }

    private fun restoreRevertedHikeAndWalk(
        hikeId: HikeId,
        original: RouteEdit.Original,
        originalRoute: List<RouteCoordinate>,
        restoredEdit: RouteEdit?
    ) {
        val stats = HikeRouteStatistics.from(original.distanceMeters, originalRoute)
        hikesState.update { list ->
            list.map { item ->
                if (item.id == hikeId) {
                    item.copy(
                        distanceMeters = original.distanceMeters,
                        durationSeconds = original.durationSeconds ?: stats.durationSeconds,
                        dateEpochMillis = original.dateEpochMillis,
                        route = originalRoute,
                        surfaceMetersByCategory = emptyMap(),
                        difficultyMetersByGrade = emptyMap(),
                        routeEdit = restoredEdit
                    )
                } else {
                    item
                }
            }
        }
        original.recordedWalk?.let { savedWalk ->
            walksState.update { list ->
                list.map { walk ->
                    if (walk.hikeId == hikeId && walk.endReason == TrailWalkEndReason.RECORDED) {
                        walk.copy(
                            startedAtEpochMillis = savedWalk.startedAtEpochMillis,
                            endedAtEpochMillis = savedWalk.endedAtEpochMillis,
                            distanceMeters = savedWalk.distanceMeters ?: savedWalk.routeDistanceMeters,
                            durationSeconds = savedWalk.durationSeconds,
                            coveredIntervals = savedWalk.coveredIntervals,
                            furthestDistanceMeters = savedWalk.furthestDistanceMeters,
                            routeDistanceMeters = savedWalk.routeDistanceMeters,
                            routeRevision = savedWalk.routeRevision
                        )
                    } else {
                        walk
                    }
                }
            }
        }
    }

    override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean): Result<Unit> {
        autoFollowGate?.await()
        nextAutoFollowException?.let { exception ->
            nextAutoFollowException = null
            throw exception
        }
        nextAutoFollowFailure?.let { failure ->
            nextAutoFollowFailure = null
            return Result.failure(failure)
        }
        var found = false
        hikesState.update { list ->
            list.map { hike ->
                if (hike.id == hikeId) {
                    found = true
                    hike.copy(autoFollowEnabled = enabled)
                } else {
                    hike
                }
            }
        }
        return if (found) Result.success(Unit) else Result.failure(NoSuchElementException("Hike not found"))
    }

    override suspend fun saveWalkInProgress(hikeId: HikeId, record: TrailWalkRecord?): Result<Unit> {
        val failure = nextWalkPersistFailure?.also { nextWalkPersistFailure = null }
        return if (failure != null) {
            Result.failure(failure)
        } else {
            openWalksByHike.update { map ->
                if (record == null) map - hikeId else map + (hikeId to record)
            }
            Result.success(Unit)
        }
    }

    override suspend fun getOpenWalksInProgress(): Result<List<TrailWalkRecord>> =
        Result.success(openWalksByHike.value.values.toList())

    override suspend fun finishWalk(
        record: TrailWalkRecord,
        endedAtEpochMillis: Long,
        reason: TrailWalkEndReason
    ): Result<HikeWalk?> {
        val failure = nextWalkFinishFailure?.also { nextWalkFinishFailure = null }
        return if (failure != null) {
            Result.failure(failure)
        } else {
            val hikeId = HikeId(record.hikeId)
            val hikeExists = hikesState.value.any { it.id == hikeId }
            val created = if (hikeExists && record.coverage.meetsMinimum) {
                HikeWalk(
                    id = UUID.randomUUID().toString(),
                    hikeId = hikeId,
                    startedAtEpochMillis = record.startedAtEpochMillis,
                    endedAtEpochMillis = maxOf(record.startedAtEpochMillis, endedAtEpochMillis),
                    distanceMeters = record.coverage.coveredMeters,
                    durationSeconds = record.activeSeconds(endedAtEpochMillis),
                    coveredIntervals = record.coverage.intervals,
                    furthestDistanceMeters = record.coverage.furthestDistanceMeters,
                    routeDistanceMeters = record.routeDistanceMeters,
                    endReason = reason,
                    routeRevision = record.routeRevision
                )
            } else {
                null
            }
            if (created != null) {
                walksState.update { list -> list + created }
            }
            openWalksByHike.update { map ->
                if (map[hikeId]?.durableWalkId == record.durableWalkId) map - hikeId else map
            }
            Result.success(created)
        }
    }

    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> {
        nextDeleteFailure?.let {
            nextDeleteFailure = null
            return Result.failure(it)
        }
        val before = hikesState.value.size
        hikesState.update { list -> list.filterNot { it.id == hikeId } }
        localStateMap.update { map -> map - hikeId }
        walksState.update { list -> list.filterNot { it.hikeId == hikeId } }
        openWalksByHike.update { map -> map - hikeId }
        owedCommunityPhotosByHike.update { map -> map - hikeId }
        deleteReply?.await()
        return if (hikesState.value.size < before) {
            Result.success(Unit)
        } else {
            Result.failure(IOException("Hike not found"))
        }
    }

    override suspend fun createOrClaimRecordingDraft(
        hikeId: HikeId,
        startedAtEpochMillis: Long,
        title: String
    ): Result<Hike> {
        val existing = hikesState.value.firstOrNull { it.id == hikeId }
        if (existing != null) {
            if (existing.isRecording) {
                localStateMap.update { map ->
                    val current = map[hikeId] ?: HikeLocalState(hikeId = hikeId)
                    map + (hikeId to current.copy(ownsRecordingDraft = true))
                }
            }
            return Result.success(existing)
        }
        val draft = Hike(
            id = hikeId,
            title = HikeTitle.bounded(title).orEmpty().ifBlank { "Hike" },
            distanceMeters = 0.0,
            dateEpochMillis = startedAtEpochMillis,
            tintHex = RouteTint.forIndex(hikesState.value.size),
            isRecording = true
        )
        hikesState.update { list -> list + draft }
        localStateMap.update { map -> map + (hikeId to HikeLocalState(hikeId = hikeId, ownsRecordingDraft = true)) }
        return Result.success(draft)
    }

    override suspend fun finalizeRecordingDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<Hike> {
        val injectedFailure = nextFinalizeFailure?.also { nextFinalizeFailure = null }
        val existing = hikesState.value.firstOrNull { it.id == hikeId }
        return when {
            injectedFailure != null -> Result.failure(injectedFailure)
            existing != null && !existing.isRecording -> Result.success(existing)
            else -> Result.success(
                commitFinalizedDraft(hikeId, title, customName, startedAtEpochMillis, prepared, existing)
            )
        }
    }

    private fun commitFinalizedDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        prepared: PreparedRecording,
        existing: Hike?
    ): Hike {
        val initialEdit = RouteEdit(assembly = prepared.assembly, notOnFoot = prepared.notOnFoot)
            .takeUnless { it.isEmpty }
        if (initialEdit != null) routeEditsByHike[hikeId] = initialEdit else routeEditsByHike.remove(hikeId)
        if (prepared.rawRoute.isNotEmpty()) {
            rawRoutesByHike[hikeId] = prepared.rawRoute
        } else {
            rawRoutesByHike.remove(hikeId)
        }
        val finalized = Hike(
            id = hikeId,
            title = HikeTitle.bounded(title).orEmpty().ifBlank { "Hike" },
            customName = HikeTitle.bounded(customName),
            distanceMeters = prepared.distanceMeters,
            durationSeconds = prepared.recordedSeconds,
            dateEpochMillis = startedAtEpochMillis,
            tintHex = existing?.tintHex ?: RouteTint.forIndex(hikesState.value.size),
            routeWidthDp = existing?.routeWidthDp ?: HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            linePattern = existing?.linePattern ?: RouteLinePattern.Default,
            routeBorderHex = existing?.routeBorderHex ?: RouteBorder.NONE_HEX,
            isRecording = false,
            route = prepared.route,
            places = existing?.places.orEmpty(),
            photos = existing?.photos.orEmpty(),
            routeEdit = initialEdit
        )
        hikesState.update { list -> list.filterNot { it.id == hikeId } + finalized }
        localStateMap.update { map ->
            val current = map[hikeId] ?: HikeLocalState(hikeId = hikeId)
            map + (
                hikeId to current.copy(
                    ownsRecordingDraft = false,
                    climbMeters = prepared.elevationGainMeters,
                    descentMeters = prepared.elevationLossMeters
                )
                )
        }
        return finalized
    }

    override suspend fun deleteRecordingDraft(hikeId: HikeId): Result<Unit> {
        val existing = hikesState.value.firstOrNull { it.id == hikeId }
        if (existing != null && existing.isRecording) {
            hikesState.update { list -> list.filterNot { it.id == hikeId } }
            localStateMap.update { map -> map - hikeId }
        }
        return Result.success(Unit)
    }

    override suspend fun deleteOwnedOrphanedRecordingDrafts(exceptHikeId: HikeId?): Result<Int> {
        val owned = localStateMap.value.filterValues { it.ownsRecordingDraft }.keys
        val toRemove = hikesState.value
            .filter { it.isRecording && it.id != exceptHikeId && owned.contains(it.id) }
            .map { it.id }
            .toSet()
        hikesState.update { list -> list.filterNot { toRemove.contains(it.id) } }
        localStateMap.update { map -> map - toRemove }
        return Result.success(toRemove.size)
    }

    override suspend fun saveDrawnTrail(
        title: String,
        distanceMeters: Double,
        route: List<RouteCoordinate>,
        madeOnEpochMillis: Long,
        places: List<TrailPoint>,
        commonsPhotos: List<CommonsTrailPhoto>
    ): Result<Hike> {
        drawnTrailCommonsPhotos = commonsPhotos
        val failure = nextDrawnTrailSaveFailure?.also { nextDrawnTrailSaveFailure = null }
        return when {
            failure != null -> Result.failure(failure)
            route.size < 2 -> Result.failure(IllegalArgumentException("A drawn trail needs at least two points"))
            else -> Result.success(commitFakeDrawnTrail(title, distanceMeters, route, madeOnEpochMillis, places))
        }.also { saved ->
            drawnTrailSaveGate?.await()
            val copied = commonsPhotos.filter { photo -> photo.localFilePath?.let { java.io.File(it).isFile } == true }
            drawnTrailCommonsPhotoFilesPresent = copied.size == commonsPhotos.size
            saved.onSuccess { hike -> keepFakeCommonsPhotos(hike.id, copied) }
        }
    }

    /** Puts the staged [photos] on the hike, as the store does once the hike itself is written. */
    private fun keepFakeCommonsPhotos(hikeId: HikeId, photos: List<CommonsTrailPhoto>) {
        val kept = photos.map { photo ->
            HikePhoto(
                id = "${hikeId.value}/${photo.id}",
                hikeId = hikeId,
                capturedAtEpochMillis = photo.capturedAtEpochMillis,
                coordinate = photo.coordinate,
                importedAuthorName = photo.credit.author,
                license = photo.toHikePhotoLicense()
            )
        }
        hikesState.update { list -> list.map { if (it.id == hikeId) it.copy(photos = it.photos + kept) else it } }
    }

    override suspend fun saveWatchWalk(
        hikeId: HikeId,
        title: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<Hike?> {
        val failure = nextWatchWalkSaveFailure?.also { nextWatchWalkSaveFailure = null }
        return when {
            failure != null -> Result.failure(failure)
            hikesState.value.any { it.id == hikeId } -> Result.success(null)
            else -> {
                watchWalkSaveCount += 1
                Result.success(
                    commitFinalizedDraft(hikeId, title, null, startedAtEpochMillis, prepared, existing = null)
                )
            }
        }
    }

    override suspend fun saveSharedHike(hike: SharedHike, hikeId: HikeId, dateEpochMillis: Long): Result<Hike?> {
        val failure = nextSharedHikeSaveFailure?.also { nextSharedHikeSaveFailure = null }
        return when {
            failure != null -> Result.failure(failure)
            hikesState.value.any { it.id == hikeId } -> Result.success(null)
            else -> Result.success(commitFakeSharedHike(hike, hikeId, dateEpochMillis))
        }
    }

    private fun commitFakeSharedHike(hike: SharedHike, hikeId: HikeId, dateEpochMillis: Long): Hike {
        val route = hike.route
        val distance = RouteGeometry.routeLengthMeters(route)
        val saved = Hike(
            id = hikeId,
            title = hike.title,
            distanceMeters = distance,
            durationSeconds = HikeRouteStatistics.from(distance, route).durationSeconds
                ?: hike.figures.durationSeconds,
            dateEpochMillis = dateEpochMillis,
            tintHex = hike.tintHex,
            trackDescription = hike.notes,
            author = hike.sharedBy,
            route = route,
            places = hike.places.mapIndexed { index, place ->
                TrailPoint(
                    id = "${hikeId.value}-place-$index",
                    hikeId = hikeId,
                    coordinate = place.coordinate,
                    name = place.name,
                    symbol = place.symbol?.rawValue,
                    note = place.note.orEmpty()
                )
            }
        )
        hikesState.update { current -> listOf(saved) + current }
        return saved
    }

    private fun commitFakeDrawnTrail(
        title: String,
        distanceMeters: Double,
        route: List<RouteCoordinate>,
        madeOnEpochMillis: Long,
        places: List<TrailPoint>
    ): Hike {
        val id = HikeId(UUID.randomUUID().toString())
        val stats = HikeRouteStatistics.from(distanceMeters, route)
        // Each place once, as the store keeps them: by element, or by standing where one kept stands.
        val kept = buildList<TrailPoint> {
            for (place in places) {
                if (!TrailPlaceHolding.holds(place, this)) add(place.copy(hikeId = id))
            }
        }
        val hike = Hike(
            id = id,
            title = HikeTitle.drawn(title, madeOnEpochMillis, EnglishHikeTitleWords),
            distanceMeters = distanceMeters,
            durationSeconds = null,
            dateEpochMillis = madeOnEpochMillis,
            tintHex = RouteTint.forIndex(hikesState.value.size),
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            linePattern = RouteLinePattern.Default,
            routeBorderHex = RouteBorder.NONE_HEX,
            route = route,
            places = kept
        )
        hikesState.update { current -> listOf(hike) + current }
        localStateMap.update { map ->
            map + (
                id to HikeLocalState(
                    hikeId = id,
                    climbMeters = stats.elevationGainMeters,
                    descentMeters = stats.elevationLossMeters
                )
                )
        }
        return hike
    }

    override suspend fun addPlace(hikeId: HikeId, place: TrailPoint): Result<Boolean> {
        val failure = nextPlaceSaveFailure?.also { nextPlaceSaveFailure = null }
        val target = if (failure == null) hikesState.value.firstOrNull { it.id == hikeId } else null
        return when {
            failure != null -> Result.failure(failure)
            target == null -> Result.failure(NoSuchElementException("Hike not found"))
            TrailPlaceHolding.isSameElement(place, target.places) -> Result.success(false)
            else -> {
                val osm = place.osm
                val idOwnedByAnotherHike = hikesState.value.any { other ->
                    other.id != hikeId && other.places.any { it.id == place.id }
                }
                val scopedId = when {
                    osm != null -> "${hikeId.value}:osm-${osm.elementType}-${osm.elementId}"
                    place.id.isBlank() || idOwnedByAnotherHike -> UUID.randomUUID().toString()
                    else -> place.id
                }
                val normalized = place.copy(
                    id = scopedId,
                    hikeId = hikeId,
                    name = BoundedText.boundedOrEmpty(place.name, TextBound.TITLE),
                    note = BoundedText.boundedOrEmpty(place.note, TextBound.NOTES)
                )
                hikesState.update { list ->
                    list.map { hike ->
                        if (hike.id == hikeId) hike.copy(places = hike.places + normalized) else hike
                    }
                }
                Result.success(true)
            }
        }
    }

    override suspend fun editPlace(
        hikeId: HikeId,
        placeId: String,
        name: String,
        symbol: TrailPlaceSymbol?,
        note: String,
        coordinate: GeoCoordinate?
    ): Result<Boolean> {
        val failure = nextPlaceSaveFailure?.also { nextPlaceSaveFailure = null }
        val existing = if (failure == null) {
            hikesState.value.firstOrNull { it.id == hikeId }?.places?.firstOrNull { it.id == placeId }
        } else {
            null
        }
        return when {
            failure != null -> Result.failure(failure)
            existing == null || !existing.isHikersOwn -> Result.success(false)
            else -> {
                val boundedName = BoundedText.boundedOrEmpty(name, TextBound.TITLE)
                val boundedNote = BoundedText.boundedOrEmpty(note, TextBound.NOTES)
                hikesState.update { list ->
                    list.map { hike ->
                        if (hike.id == hikeId) {
                            hike.copy(
                                places = hike.places.map { place ->
                                    if (place.id == placeId) {
                                        place.copy(
                                            coordinate = coordinate ?: place.coordinate,
                                            elevationMeters = place.elevationMeters.takeIf { coordinate == null },
                                            name = boundedName,
                                            symbol = symbol?.rawValue,
                                            note = boundedNote
                                        )
                                    } else {
                                        place
                                    }
                                }
                            )
                        } else {
                            hike
                        }
                    }
                }
                Result.success(true)
            }
        }
    }

    override suspend fun removePlace(hikeId: HikeId, placeId: String): Result<Unit> {
        nextPlaceSaveFailure?.let {
            nextPlaceSaveFailure = null
            return Result.failure(it)
        }
        hikesState.update { list ->
            list.map { hike ->
                if (hike.id == hikeId) {
                    hike.copy(
                        places = hike.places.filterNot { it.id == placeId },
                        photos = hike.photos.map { photo ->
                            if (photo.placeId == placeId) photo.copy(placeId = null) else photo
                        }
                    )
                } else {
                    hike
                }
            }
        }
        return Result.success(Unit)
    }

    override suspend fun addCameraPhoto(
        hikeId: HikeId,
        rawBytes: ByteArray,
        capturedAtEpochMillis: Long?,
        coordinate: GeoCoordinate?,
        placeId: String?,
        saveToSystemLibrary: Boolean,
        photoId: String
    ): Result<HikePhoto> {
        photoSaveGate?.await()
        val failure = nextPhotoSaveFailure?.also { nextPhotoSaveFailure = null }
        val target = if (failure == null) hikesState.value.firstOrNull { it.id == hikeId } else null
        return when {
            failure != null -> Result.failure(failure)
            target == null -> Result.failure(NoSuchElementException("Hike not found"))
            else -> {
                val resolvedPlaceId = placeId?.takeIf { id -> target.places.any { it.id == id } }
                val photo = HikePhoto(
                    id = photoId,
                    hikeId = hikeId,
                    capturedAtEpochMillis = capturedAtEpochMillis ?: System.currentTimeMillis(),
                    pathExtension = HikePhoto.DEFAULT_PATH_EXTENSION,
                    coordinate = coordinate,
                    placeId = resolvedPlaceId
                )
                photoBytesById[photo.id] = rawBytes
                hikesState.update { list ->
                    list.map { hike -> if (hike.id == hikeId) hike.copy(photos = hike.photos + photo) else hike }
                }
                if (saveToSystemLibrary) {
                    mirroredCameraPhotoIds.add(photo.id)
                }
                Result.success(photo)
            }
        }
    }

    override suspend fun addPickedPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        assetLocalIdentifier: String?,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?,
        photoId: String
    ): Result<HikePhoto> {
        photoSaveGate?.await()
        val failure = nextPhotoSaveFailure?.also { nextPhotoSaveFailure = null }
        val extension = if (failure == null) ImageDataFormat.detectExtension(bytes) else null
        val target = if (failure == null && extension != null) {
            hikesState.value.firstOrNull { it.id == hikeId }
        } else {
            null
        }
        return when {
            failure != null -> Result.failure(failure)
            extension == null -> Result.failure(IOException("Unsupported image format"))
            target == null -> Result.failure(NoSuchElementException("Hike not found"))
            else -> commitFakePickedPhoto(
                target = target,
                extension = extension,
                assetLocalIdentifier = assetLocalIdentifier,
                fallbackCoordinate = fallbackCoordinate,
                placeId = placeId,
                photoId = photoId
            ).onSuccess { stored -> photoBytesById.putIfAbsent(stored.id, bytes) }
        }
    }

    private fun commitFakePickedPhoto(
        target: Hike,
        extension: String,
        assetLocalIdentifier: String?,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?,
        photoId: String
    ): Result<HikePhoto> {
        val existing = assetLocalIdentifier?.let { assetId ->
            target.photos.firstOrNull { it.assetLocalIdentifier == assetId }
        }
        val resolvedPlaceId = placeId?.takeIf { id -> target.places.any { it.id == id } }
        return if (existing != null) {
            val resultPhoto = if (resolvedPlaceId != null && existing.placeId != resolvedPlaceId) {
                val updated = existing.copy(placeId = resolvedPlaceId)
                hikesState.update { list ->
                    list.map { hike ->
                        if (hike.id == target.id) {
                            hike.copy(photos = hike.photos.map { if (it.id == existing.id) updated else it })
                        } else {
                            hike
                        }
                    }
                }
                updated
            } else {
                existing
            }
            Result.success(resultPhoto)
        } else {
            val walks = walksState.value.filter { it.hikeId == target.id }
            val plan = if (placeId == null) {
                HikePhotoSearchPlan.build(route = target.route, walks = walks, profileRoute = true)
            } else {
                null
            }
            val resolution = PickedPhotoPlacement.resolve(
                metadata = PickedPhotoMetadata(),
                plan = plan,
                fallbackCoordinate = fallbackCoordinate,
                nowEpochMillis = System.currentTimeMillis()
            )
            val photo = HikePhoto(
                id = photoId,
                hikeId = target.id,
                capturedAtEpochMillis = resolution.capturedAtEpochMillis,
                pathExtension = extension,
                coordinate = resolution.coordinate,
                assetLocalIdentifier = assetLocalIdentifier,
                matchEvidence = resolution.matchEvidence,
                placeId = resolvedPlaceId
            )
            hikesState.update { list ->
                list.map { hike -> if (hike.id == target.id) hike.copy(photos = hike.photos + photo) else hike }
            }
            Result.success(photo)
        }
    }

    override suspend fun addPickedPhotoUri(
        hikeId: HikeId,
        uriString: String,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?
    ): Result<HikePhoto> {
        val (assetId, bytes) = pickedPhotoUriPayloads[uriString]
            ?: return Result.failure(IOException("Unable to read picked photo URI"))
        return addPickedPhoto(hikeId, bytes, assetId, fallbackCoordinate, placeId)
    }

    override suspend fun addDiscoveredPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        match: LibraryPhotoMatch,
        expectedPlanFingerprint: Long
    ): Result<HikePhoto?> {
        val failure = nextPhotoSaveFailure?.also { nextPhotoSaveFailure = null }
        val target = if (failure == null) hikesState.value.firstOrNull { it.id == hikeId } else null
        return when {
            failure != null -> Result.failure(failure)
            target == null -> Result.failure(NoSuchElementException("Hike not found"))
            else -> commitFakeDiscoveredPhoto(target, bytes, match, expectedPlanFingerprint)
        }
    }

    private fun commitFakeDiscoveredPhoto(
        target: Hike,
        bytes: ByteArray,
        match: LibraryPhotoMatch,
        expectedPlanFingerprint: Long
    ): Result<HikePhoto?> {
        val walks = walksState.value.filter { it.hikeId == target.id }
        val currentFingerprint = HikePhotoSearchPlan.fingerprint(target.route, walks)
        val existing = target.photos.firstOrNull { it.assetLocalIdentifier == match.asset.localIdentifier }
        return when {
            currentFingerprint != expectedPlanFingerprint -> Result.success(null)
            existing != null -> Result.success(existing)
            else -> {
                val extension = ImageDataFormat.detectExtension(bytes) ?: HikePhoto.DEFAULT_PATH_EXTENSION
                val photo = HikePhoto(
                    id = UUID.randomUUID().toString(),
                    hikeId = target.id,
                    capturedAtEpochMillis = match.asset.createdAtEpochMillis,
                    pathExtension = extension,
                    coordinate = match.coordinate,
                    assetLocalIdentifier = match.asset.localIdentifier,
                    matchEvidence = match.evidence
                )
                photoBytesById[photo.id] = bytes
                hikesState.update { list ->
                    list.map { hike -> if (hike.id == target.id) hike.copy(photos = hike.photos + photo) else hike }
                }
                Result.success(photo)
            }
        }
    }

    override suspend fun removePhoto(hikeId: HikeId, photoId: String): Result<Unit> {
        nextPhotoRemoveFailure?.let {
            nextPhotoRemoveFailure = null
            return Result.failure(it)
        }
        photoBytesById.remove(photoId)
        hikesState.update { list ->
            list.map { hike ->
                if (hike.id == hikeId) {
                    hike.copy(photos = hike.photos.filterNot { it.id == photoId })
                } else {
                    hike
                }
            }
        }
        return Result.success(Unit)
    }

    override suspend fun readPhotoBytes(photo: HikePhoto): ByteArray? =
        if (photo.recordsPlaceOnly) null else photoBytesById[photo.id]

    override suspend fun readPhotoThumbnailBytes(photo: HikePhoto): ByteArray? = readPhotoBytes(photo)

    override suspend fun hasPhotoFile(photo: HikePhoto): Boolean =
        !photo.recordsPlaceOnly && photoBytesById.containsKey(photo.id)

    /** How many times a photo copy for the share sheet was asked for. */
    var sharePhotoPreparations: Int = 0
        private set

    override suspend fun prepareSharePhotoFile(
        hikeTitle: String,
        positionOneBased: Int,
        photo: HikePhoto
    ): Result<app.openhikes.core.data.PreparedSharePhoto> {
        sharePhotoPreparations += 1
        val bytes = readPhotoBytes(photo)
            ?: return Result.failure(IOException("Photo file is not on this device"))
        val temp = File.createTempFile("share-${UUID.randomUUID()}-", ".${photo.pathExtension}")
        temp.writeBytes(bytes)
        val stem = hikeTitle.ifBlank { "Hike" }
        return Result.success(
            app.openhikes.core.data.PreparedSharePhoto(
                file = temp,
                displayName = "$stem-$positionOneBased.${photo.pathExtension}",
                mimeType = "image/${photo.pathExtension}",
                creditText = PhotoCreditNotice.of(photo, TestPhotoCreditWording)?.text
            )
        )
    }

    override suspend fun prepareHikeArchiveFileName(
        hikeId: HikeId,
        allowedMissingPhotoIds: Set<String>
    ): Result<HikeArchiveSavePlan> {
        val hike = hikesState.value.firstOrNull { it.id == hikeId }
            ?: return Result.failure(NoSuchElementException("Hike not found"))
        return try {
            val hasPhoto = { photo: HikePhoto -> photoBytesById.containsKey(photo.id) }
            val fileName = HikePhotoArchiveBuilder.validate(
                hike = hike,
                hasPhoto = hasPhoto,
                photoByteCount = { photoBytesById[it.id]?.size?.toLong() },
                allowedMissingPhotoIds = allowedMissingPhotoIds
            )
            Result.success(
                HikeArchiveSavePlan(
                    fileName = fileName,
                    photoIds = HikePhotoArchiveBuilder.inspect(hike, hasPhoto).includedPhotoIds
                )
            )
        } catch (error: IOException) {
            Result.failure(error)
        }
    }

    override suspend fun exportHikeArchive(
        hikeId: HikeId,
        allowedMissingPhotoIds: Set<String>
    ): Result<ExportedHikeArchive> {
        exportHikeArchiveCalls += 1
        return buildFakeHikeArchive(hikeId, allowedMissingPhotoIds)
    }

    override suspend fun exportHikeArchiveToUri(
        hikeId: HikeId,
        uriString: String,
        allowedMissingPhotoIds: Set<String>,
        requiredPhotoIds: Set<String>
    ): Result<Unit> {
        exportHikeArchiveToUriCalls += 1
        val hike = hikesState.value.firstOrNull { it.id == hikeId }
        val refusal = if (hike != null && nextExportFailure == null) {
            runCatching {
                HikePhotoArchiveBuilder.validate(
                    hike = hike,
                    hasPhoto = { photoBytesById.containsKey(it.id) },
                    photoByteCount = { photoBytesById[it.id]?.size?.toLong() },
                    allowedMissingPhotoIds = allowedMissingPhotoIds,
                    requiredPhotoIds = requiredPhotoIds
                )
            }.exceptionOrNull()
        } else {
            null
        }
        return refusal?.let { Result.failure(it) }
            ?: buildFakeHikeArchive(hikeId, allowedMissingPhotoIds).map { archive ->
                lastExportedArchiveUri = uriString to archive.zipBytes
            }
    }

    /**
     * Holds every [prepareShareFile] call until completed, so a test can see the screen while a
     * share is being written.
     */
    var shareGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var nextShareFailure: Throwable? = null
    private val preparedShares = mutableListOf<PreparedShareFile>()
    val preparedShareFiles: List<PreparedShareFile>
        get() = preparedShares.toList()
    var lastSharedArchiveZipBytes: ByteArray? = null
        private set

    fun removePhotoBytesForTest(photoId: String) {
        photoBytesById.remove(photoId)
    }

    /** Names the file the real repository would write, without writing anything. */
    override suspend fun prepareShareFile(
        hikeId: HikeId,
        format: HikeExportFormat,
        allowedMissingPhotoIds: Set<String>
    ): Result<PreparedShareFile> {
        shareGate?.await()
        val failure = nextShareFailure?.also { nextShareFailure = null }
        val hike = hikesState.value.firstOrNull { it.id == hikeId }
        return when {
            failure != null -> Result.failure(failure)
            hike == null -> Result.failure(NoSuchElementException("Hike not found"))
            else -> try {
                val fileName = when (format) {
                    HikeExportFormat.GPX -> GpxExporter.fileName(hike)
                    HikeExportFormat.PHOTO_ARCHIVE -> {
                        val archive = HikePhotoArchiveBuilder.build(
                            hike = hike,
                            readPhotoBytes = { photoBytesById[it.id] },
                            allowedMissingPhotoIds = allowedMissingPhotoIds
                        )
                        lastSharedArchiveZipBytes = archive.zipBytes
                        archive.fileName
                    }
                }
                val prepared = PreparedShareFile(
                    file = File(File("shared_hikes", UUID.randomUUID().toString()), fileName),
                    displayName = fileName,
                    mimeType = format.mimeType,
                    exceedsGpxImportLimits = format == HikeExportFormat.GPX && gpxExportsExceedImportLimits
                )
                preparedShares += prepared
                Result.success(prepared)
            } catch (error: IOException) {
                Result.failure(error)
            }
        }
    }

    override suspend fun discardPreparedHikeShare(prepared: PreparedShareFile) {
        preparedShares.remove(prepared)
    }

    /** The GPX files [prepareGpxShareFile] was handed, oldest first. */
    val sharedGpxFiles: MutableList<ExportedGpx> = mutableListOf()

    /** Names the file the real repository would write, without writing anything or reading the library. */
    override suspend fun prepareGpxShareFile(exported: ExportedGpx): Result<PreparedShareFile> {
        shareGate?.await()
        nextShareFailure?.let { failure ->
            nextShareFailure = null
            return Result.failure(failure)
        }
        sharedGpxFiles += exported
        val prepared = PreparedShareFile(
            file = File(File("shared_hikes", UUID.randomUUID().toString()), exported.fileName),
            displayName = exported.fileName,
            mimeType = HikeExportFormat.GPX.mimeType
        )
        preparedShares += prepared
        return Result.success(prepared)
    }

    private fun buildFakeHikeArchive(
        hikeId: HikeId,
        allowedMissingPhotoIds: Set<String> = emptySet()
    ): Result<ExportedHikeArchive> {
        val failure = nextExportFailure?.also { nextExportFailure = null }
        val hike = if (failure == null) hikesState.value.firstOrNull { it.id == hikeId } else null
        return when {
            failure != null -> Result.failure(failure)
            hike != null -> try {
                Result.success(
                    HikePhotoArchiveBuilder.build(
                        hike = hike,
                        readPhotoBytes = { photoBytesById[it.id] },
                        allowedMissingPhotoIds = allowedMissingPhotoIds
                    )
                )
            } catch (error: IOException) {
                Result.failure(error)
            }
            else -> Result.failure(NoSuchElementException("Hike not found"))
        }
    }

    override suspend fun measurePhotoStorageBytes(): Long =
        simulatedPhotoStorageBytes ?: photoBytesById.values.sumOf { it.size.toLong() }

    override suspend fun reclaimOrphanedPhotos(): Result<Int> {
        reclaimOrphanedPhotosCalls += 1
        return Result.success(0)
    }

    override suspend fun saveCustomHikeOrder(orderedIds: List<HikeId>): Result<Unit> {
        saveOrderGate?.await()
        val failure = nextOrderFailure?.also { nextOrderFailure = null }
        if (failure != null) return Result.failure(failure)
        localStateMap.update { current ->
            val updated = HashMap(current)
            orderedIds.forEachIndexed { index, hikeId ->
                val prior = updated[hikeId] ?: HikeLocalState(hikeId = hikeId)
                updated[hikeId] = prior.copy(listOrder = index)
            }
            updated
        }
        return Result.success(Unit)
    }

    override suspend fun clearCustomHikeOrder(): Result<Unit> {
        val failure = nextOrderFailure?.also { nextOrderFailure = null }
        if (failure != null) return Result.failure(failure)
        localStateMap.update { current ->
            current.mapValues { (_, state) -> state.copy(listOrder = null) }
        }
        return Result.success(Unit)
    }

    override suspend fun validateElevationMetrics(hikeIds: List<HikeId>): Result<Boolean> {
        validateElevationCalls += 1
        var changed = false
        val hikesById = hikesState.value.associateBy { it.id }
        localStateMap.update { current ->
            val updated = HashMap(current)
            for (hikeId in hikeIds) {
                val hike = hikesById[hikeId] ?: continue
                val measured = RouteElevationRevision.measure(hike.route)
                val prior = updated[hikeId]
                val upToDate = prior?.elevationRouteRevision == measured.revision &&
                    prior.climbMeters == measured.climbMeters &&
                    prior.descentMeters == measured.descentMeters
                val hasMeasuredElevation = measured.climbMeters != null || measured.descentMeters != null
                val shouldUpdate = !upToDate && (prior != null || hasMeasuredElevation)
                if (shouldUpdate) {
                    updated[hikeId] = (prior ?: HikeLocalState(hikeId = hikeId)).copy(
                        climbMeters = measured.climbMeters,
                        descentMeters = measured.descentMeters,
                        elevationRouteRevision = measured.revision
                    )
                    changed = true
                }
            }
            updated
        }
        return Result.success(changed)
    }

    override suspend fun computeLibraryTotals(asOfEpochMillis: Long, zoneId: ZoneId): Result<LibraryTotals> {
        val failure = nextTotalsFailure?.also { nextTotalsFailure = null }
        if (failure != null) return Result.failure(failure)
        val (hikeFacts, walkFacts) = libraryFacts()
        return Result.success(
            LibraryTotals.compute(
                hikes = hikeFacts,
                walks = walkFacts,
                asOfEpochMillis = asOfEpochMillis,
                zoneId = zoneId
            )
        )
    }

    /** Fails the next [computeLibraryHistory] once with this error, as a library that cannot be read. */
    var nextHistoryFailure: Throwable? = null

    /** How many times [computeLibraryHistory] has read the library. */
    var historyReadCount: Int = 0
        private set

    override suspend fun computeLibraryHistory(asOfEpochMillis: Long, zoneId: ZoneId): Result<LibraryHistory> {
        historyReadCount += 1
        val failure = nextHistoryFailure?.also { nextHistoryFailure = null }
        if (failure != null) return Result.failure(failure)
        val (hikeFacts, walkFacts) = libraryFacts()
        return Result.success(
            LibraryHistory.of(hikes = hikeFacts, walks = walkFacts, asOfEpochMillis = asOfEpochMillis, zoneId = zoneId)
        )
    }

    /** The facts Totals and the History are read from, swept as the store sweeps them. */
    private fun libraryFacts(): Pair<List<LibraryHikeFacts>, List<LibraryWalkFacts>> {
        val finished = hikesState.value.filterNot { it.isRecording }
        val revisions = finished.associate { it.id to TrailWalkRecord.routeRevision(it.route) }
        val routesById = finished.associate { it.id to it.route }
        val recordedWalks = walksState.value
            .filter { it.endReason == TrailWalkEndReason.RECORDED }
            .associateBy { it.hikeId }
        val hikeFacts = finished.map { hike ->
            LibraryHikeFacts.of(
                hikeId = hike.id,
                title = hike.displayTitle,
                dateEpochMillis = hike.dateEpochMillis,
                distanceMeters = hike.distanceMeters,
                isFromCommunity = hike.importedFromListingId != null,
                route = hike.route,
                recordedWalk = recordedWalks[hike.id]
            )
        }
        val walkFacts = walksState.value.map { walk ->
            val coverage = walk.coverage
            val isRecordingsOwn = walk.endReason == TrailWalkEndReason.RECORDED
            val currentRevision = revisions[walk.hikeId]
            val trailHasChanged = currentRevision != null && !walk.isAlong(currentRevision)
            val route = if (!isRecordingsOwn && !trailHasChanged) routesById[walk.hikeId] else null
            val profile = route?.let { RouteProfile.from(it) }
            val climb = profile?.climb(coverage)?.gainMeters ?: 0.0
            val footprint = profile?.let { LibraryFootprint.Line(it).footprint(coverage.ranges) }
            LibraryWalkFacts(
                hikeId = walk.hikeId,
                startedAtEpochMillis = walk.startedAtEpochMillis,
                endedAtEpochMillis = walk.endedAtEpochMillis,
                coveredMeters = coverage.coveredMeters,
                walkedMeters = coverage.walkedMeters,
                activeSeconds = walk.activeSeconds,
                climbMeters = climb,
                highestMeters = route?.let { profile?.highestMeters(it, coverage.ranges) },
                isRecordingsOwn = isRecordingsOwn,
                trailHasChanged = trailHasChanged,
                footprint = footprint,
                walkId = walk.id,
                coveredFraction = walk.coveredFraction
            )
        }
        return hikeFacts to walkFacts
    }

    var nextCommunityImportFailure: Throwable? = null

    /** When set, [importCommunityTrail] waits for it before it reads any staged photo. */
    var communityImportGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var nextCommunityPhotoFailureIndices: Set<Int> = emptySet()

    /** Whether a retry can fetch an owed photo again when it is not offered a readable staged copy. */
    var communityPhotoDownloadsSucceed: Boolean = true
    var nextCommunityPhotoRetryFailure: Throwable? = null

    /** Commons ids of the staged copies each [retryCommunityPhotoImport] call was offered. */
    val communityPhotoRetryStagedIds: MutableList<List<String>> = mutableListOf()
    private val owedCommunityPhotosByHike = MutableStateFlow<Map<HikeId, List<CommonsTrailPhoto>>>(emptyMap())

    /** Records [photos] as owed to [hikeId], as an interrupted or partly failed import would. */
    fun seedOwedCommunityPhotos(hikeId: HikeId, photos: List<CommonsTrailPhoto>) {
        owedCommunityPhotosByHike.update { it + (hikeId to photos) }
    }

    override fun observeMissingCommunityPhotoCount(hikeId: HikeId): Flow<Int> =
        owedCommunityPhotosByHike.map { owed -> owed[hikeId].orEmpty().size }

    override suspend fun importCommunityTrail(
        listing: CommunityListing,
        route: List<RouteCoordinate>,
        commonsPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityImportOutcome> {
        communityImportGate?.await()
        val failure = nextCommunityImportFailure?.also { nextCommunityImportFailure = null }
        val existing = hikesState.value.firstOrNull { !it.isRecording && it.importedFromListingId == listing.id }
        return when {
            failure != null -> Result.failure(failure)
            route.size < 2 -> Result.failure(IllegalArgumentException("Route needs at least 2 points"))
            existing != null -> {
                val repaired = settleOwedCommunityPhotos(existing.id, listing.id, commonsPhotos, downloads = false)
                Result.success(
                    CommunityImportOutcome(
                        hikeId = existing.id,
                        importedPhotoCount = repaired.importedCount,
                        missingPhotoCount = repaired.missingCount
                    )
                )
            }
            else -> insertFakeCommunityImport(listing, route, commonsPhotos)
        }
    }

    private fun insertFakeCommunityImport(
        listing: CommunityListing,
        route: List<RouteCoordinate>,
        commonsPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityImportOutcome> {
        val hikeId = HikeId(UUID.randomUUID().toString())
        val distanceMeters = app.openhikes.core.model.RouteGeometry.routeLengthMeters(route)
        val forcedFails = nextCommunityPhotoFailureIndices.also { nextCommunityPhotoFailureIndices = emptySet() }
        val imported = mutableListOf<HikePhoto>()
        val owed = mutableListOf<CommonsTrailPhoto>()
        commonsPhotos.distinctBy { it.id }.forEachIndexed { index, photo ->
            val bytes = if (index in forcedFails) null else readStagedCommunityPhoto(photo)
            if (bytes == null) owed.add(photo) else imported.add(landCommunityPhoto(hikeId, listing.id, photo, bytes))
        }
        val hike = Hike(
            id = hikeId,
            title = listing.title,
            distanceMeters = distanceMeters,
            dateEpochMillis = System.currentTimeMillis(),
            tintHex = listing.tintHex,
            trackDescription = listing.notes,
            route = route,
            photos = imported,
            importedFromListingId = listing.id
        )
        hikesState.update { listOf(hike) + it }
        if (owed.isNotEmpty()) seedOwedCommunityPhotos(hikeId, owed)
        totalsRevisionCounter.incrementAndGet()
        return Result.success(
            CommunityImportOutcome(
                hikeId = hikeId,
                importedPhotoCount = imported.size,
                missingPhotoCount = owed.size
            )
        )
    }

    override suspend fun retryCommunityPhotoImport(
        hikeId: HikeId,
        stagedPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityPhotoCopyResult> {
        communityPhotoRetryStagedIds.add(stagedPhotos.map { it.id })
        val failure = nextCommunityPhotoRetryFailure?.also { nextCommunityPhotoRetryFailure = null }
        val target = hikesState.value.firstOrNull { it.id == hikeId }
        return when {
            failure != null -> Result.failure(failure)
            target == null -> Result.failure(NoSuchElementException("Hike not found"))
            else -> Result.success(
                settleOwedCommunityPhotos(
                    hikeId = hikeId,
                    listingId = target.importedFromListingId.orEmpty(),
                    stagedPhotos = stagedPhotos,
                    downloads = true
                )
            )
        }
    }

    private fun settleOwedCommunityPhotos(
        hikeId: HikeId,
        listingId: String,
        stagedPhotos: List<CommonsTrailPhoto>,
        downloads: Boolean
    ): CommunityPhotoCopyResult {
        val stagedById = stagedPhotos.associateBy { it.id }
        val landed = mutableListOf<HikePhoto>()
        val stillOwed = mutableListOf<CommonsTrailPhoto>()
        for (photo in owedCommunityPhotosByHike.value[hikeId].orEmpty()) {
            val bytes = stagedById[photo.id]?.let(::readStagedCommunityPhoto)
                ?: if (downloads && communityPhotoDownloadsSucceed) CommunityTestFixtures.TINY_JPEG_BYTES else null
            if (bytes == null) stillOwed.add(photo) else landed.add(landCommunityPhoto(hikeId, listingId, photo, bytes))
        }
        owedCommunityPhotosByHike.update { owed ->
            if (stillOwed.isEmpty()) owed - hikeId else owed + (hikeId to stillOwed)
        }
        if (landed.isNotEmpty()) {
            hikesState.update { list ->
                list.map { h -> if (h.id == hikeId) h.copy(photos = h.photos + landed) else h }
            }
        }
        return CommunityPhotoCopyResult(importedCount = landed.size, missingCount = stillOwed.size)
    }

    private fun readStagedCommunityPhoto(photo: CommonsTrailPhoto): ByteArray? =
        photo.localFilePath?.let { File(it) }?.takeIf { it.isFile }?.readBytes()

    private fun landCommunityPhoto(
        hikeId: HikeId,
        listingId: String,
        photo: CommonsTrailPhoto,
        bytes: ByteArray
    ): HikePhoto {
        val photoId = UUID.nameUUIDFromBytes("${hikeId.value}/${photo.id}".toByteArray()).toString()
        photoBytesById[photoId] = bytes
        return HikePhoto(
            id = photoId,
            hikeId = hikeId,
            capturedAtEpochMillis = photo.capturedAtEpochMillis,
            coordinate = photo.coordinate,
            importedFromListingId = listingId,
            importedAuthorName = photo.credit.author,
            license = photo.toHikePhotoLicense()
        )
    }

    override suspend fun seedFixtureIfConfigured(): HikeId? {
        val (fileName, bytes) = seededFixtureBytes ?: return null
        val result = importGpxBytes(bytes, fileName)
        return (result as? GpxImportResult.Success)?.importedHikes?.firstOrNull()?.id
    }

    private companion object {
        /** 2027-01-01T00:00:00Z, after every bundled fixture was walked, so an import keeps their times. */
        const val IMPORT_NOW_EPOCH_MILLIS = 1_798_761_600_000L
    }
}
