package app.openhikes.core.data

import android.content.Context
import android.database.SQLException
import androidx.room.withTransaction
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.HikeTitleEdit
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.LibraryHikeKeyRow
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityImportOutcome
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityPhotoCopyResult
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeCommonsPhotos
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
import app.openhikes.core.model.LibraryHistory
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.LibraryTotals
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditSources
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailVersion
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Room-backed [HikeRepository] enforcing portable vs. device-local separation,
 * off-main GPX parsing/export, live recording draft storage, and deterministic test overrides.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
internal class OfflineFirstHikeRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikePhotoDao: HikePhotoDao,
    private val hikeWalkDao: HikeWalkDao,
    private val hikeLocalStateDao: HikeLocalStateDao,
    private val photoStore: HikePhotoStore,
    photoLibraryMirror: PhotoLibraryMirror,
    private val photoFileIo: PhotoFileIo,
    commonsPhotoSource: CommonsPhotoSource,
    communityStagingManager: CommunityStagingManager,
    gpxFileSource: GpxFileSource,
    private val bundledGpxFixtureSource: BundledGpxFixtureSource,
    private val launchConfigHolder: LaunchConfigHolder,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    cameraCaptureTempStore: CameraCaptureTempStore = CameraCaptureTempStore(
        rootDir = File(context.cacheDir, CameraCaptureTempStore.DIRECTORY_NAME),
        clock = clock,
        ioDispatcher = ioDispatcher
    ),
    shareCache: ShareCache = ShareCache(context, clock, ioDispatcher, sweepScheduler = {}),
    recordingDraftPlacesJournal: RecordingDraftPlacesJournal = RecordingDraftPlacesJournal { _, _ ->
        Result.success(false)
    },
    libraryStorage: LibraryStorage = LibraryStorage.Durable,
    private val libraryLineStore: LibraryLineStore = LibraryLineStore(hikeDao, defaultDispatcher),
    photoStagingManager: PhotoStagingManager = PhotoStagingManager(context, ioDispatcher),
    private val routeCommits: TrailRouteCommits = TrailRouteCommits()
) : HikeRepository {
    private val gpxSaveSnapshots =
        GpxSaveSnapshotStore(File(context.cacheDir, "gpx_save_snapshots"), clock, ioDispatcher, photoFileIo)

    private val hasSeededFixture = AtomicBoolean(false)
    private val hasConsumedFirstSaveFailure = AtomicBoolean(false)
    internal var singleHikeArchiveLimits: HikeArchiveLimits = HikeArchiveLimits()
    internal var buildPhotoSearchPlan: (List<RouteCoordinate>, List<HikeWalk>) -> HikePhotoSearchPlan =
        { route, walks -> HikePhotoSearchPlan.build(route = route, walks = walks, profileRoute = true) }

    /** The UI-testing launch flag's one simulated failed save, spent by the first save to ask. */
    private val shouldFailFirstSave: () -> Boolean = {
        launchConfigHolder.current.value.failsFirstSave && !hasConsumedFirstSaveFailure.getAndSet(true)
    }
    private val totalsRevisionCounter = AtomicLong(0L)
    private val localStateRepairer = HikeLocalStateRepairer(
        hikeDao = hikeDao,
        hikeLocalStateDao = hikeLocalStateDao,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )
    private val drawnTrailPhotoStore = HikeCommonsPhotoStore(
        database = database,
        hikeDao = hikeDao,
        hikePhotoDao = hikePhotoDao,
        photoStore = photoStore,
        clock = clock,
        ioDispatcher = ioDispatcher
    )
    private val gpxImportStore = GpxImportStore(
        routeCommits = routeCommits,
        titleWords = AndroidHikeTitleWords(context),
        database = database,
        hikeDao = hikeDao,
        trailPointDao = trailPointDao,
        hikePhotoDao = hikePhotoDao,
        localStateRepairer = localStateRepairer,
        clock = clock,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )
    private val documentImporter = GpxDocumentImporter(
        gpxFileSource = gpxFileSource,
        gpxImportStore = gpxImportStore,
        archiveImportStore = HikeArchiveImportStore(
            stagingManager = photoStagingManager,
            gpxImportStore = gpxImportStore,
            photoStore = photoStore,
            clock = clock,
            ioDispatcher = ioDispatcher,
            defaultDispatcher = defaultDispatcher,
            archiveLimits = { singleHikeArchiveLimits }
        )
    )
    private val recordingDraftStore = RecordingDraftStore(
        routeCommits = routeCommits,
        database = database,
        hikeDao = hikeDao,
        trailPointDao = trailPointDao,
        hikePhotoDao = hikePhotoDao,
        hikeWalkDao = hikeWalkDao,
        hikeLocalStateDao = hikeLocalStateDao,
        localStateRepairer = localStateRepairer,
        photoStore = photoStore,
        shouldFailFirstSave = shouldFailFirstSave,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )
    private val walkPersistenceStore = WalkPersistenceStore(
        database = database,
        hikeDao = hikeDao,
        hikeWalkDao = hikeWalkDao,
        hikeLocalStateDao = hikeLocalStateDao,
        shouldFailFirstSave = shouldFailFirstSave,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )
    private val routeEditStore = RouteEditStore(
        routeCommits = routeCommits,
        database = database,
        hikeDao = hikeDao,
        hikeWalkDao = hikeWalkDao,
        localStateRepairer = localStateRepairer,
        shouldFailFirstSave = shouldFailFirstSave,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )
    private val hikePlaceStore = HikePlaceStore(
        database = database,
        hikeDao = hikeDao,
        trailPointDao = trailPointDao,
        hikePhotoDao = hikePhotoDao,
        clock = clock,
        shouldFailFirstSave = shouldFailFirstSave,
        ioDispatcher = ioDispatcher,
        recordingJournal = recordingDraftPlacesJournal,
        libraryStorage = libraryStorage
    )
    private val communityImportStore = CommunityImportStore(
        database = database,
        hikeDao = hikeDao,
        hikePhotoDao = hikePhotoDao,
        localStateRepairer = localStateRepairer,
        photoStore = photoStore,
        commonsPhotoSource = commonsPhotoSource,
        stagingManager = communityStagingManager,
        clock = clock,
        shouldFailFirstSave = shouldFailFirstSave,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )
    private val hikePhotoImportStore = HikePhotoImportStore(
        database = database,
        hikeDao = hikeDao,
        trailPointDao = trailPointDao,
        hikeWalkDao = hikeWalkDao,
        hikePhotoDao = hikePhotoDao,
        photoStore = photoStore,
        photoLibraryMirror = photoLibraryMirror,
        photoFileIo = photoFileIo,
        cameraCaptureTempStore = cameraCaptureTempStore,
        clock = clock,
        shouldFailFirstSave = shouldFailFirstSave,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
        shareCache = shareCache,
        creditWording = ResourcePhotoCreditWording(context),
        stagingManager = photoStagingManager,
        archiveLimits = { singleHikeArchiveLimits },
        buildSearchPlan = { route, walks -> buildPhotoSearchPlan(route, walks) }
    )
    private val libraryMetricsStore = LibraryMetricsStore(
        hikeDao = hikeDao,
        hikeWalkDao = hikeWalkDao,
        hikeLocalStateDao = hikeLocalStateDao,
        gpxImportStore = gpxImportStore,
        bundledGpxFixtureSource = bundledGpxFixtureSource,
        clock = clock,
        shouldFailFirstSave = shouldFailFirstSave,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )

    override val hikes: Flow<List<HikeSummary>> = combine(
        hikeDao.observeAllHikes(),
        hikeLocalStateDao.observeAll(),
        hikeWalkDao.observeWalkCounts()
    ) { entities, localStates, walkCounts ->
        val existingByHikeId = localStates.associateBy { it.hikeId }
        val resolvedByHikeId = localStateRepairer.repairMissingForHikes(entities, existingByHikeId)
        val walkCountsByHikeId = walkCounts.associate { it.hikeId to it.walkCount }
        entities.map { entity ->
            entity.toSummary(
                localState = resolvedByHikeId[entity.id],
                walkCount = walkCountsByHikeId[entity.id] ?: 0
            )
        }
    }.flowOn(defaultDispatcher)

    override val libraryLines: Flow<List<LibraryLine>> = libraryLineStore.lines

    private val walkCountChanges: Flow<Int> = hikeWalkDao.observeTotalWalkCount()

    /**
     * Totals' records name their hikes, so a rename sums Totals again; nothing else written to a
     * hike's row that no outing is made of (a color, auto-follow, a breakdown) does.
     */
    override val totalsInvalidation: Flow<Long> = libraryInvalidation(
        hikeDao.observeLibraryHikeKeys().distinctUntilChanged()
    )

    /**
     * Route chunks and walks are written only when a route or a walk is made, changed or deleted,
     * so any write to either counts; a hike's row counts only when a column an outing is read from
     * changes, never its name or its look.
     */
    override val libraryOutingsInvalidation: Flow<Long> = libraryInvalidation(
        hikeDao.observeLibraryHikeKeys()
            .map { rows -> rows.map { row -> row.copy(title = "", customName = null) } }
            .distinctUntilChanged()
    )

    override val trailVersions: Flow<Map<HikeId, TrailVersion>> = hikeDao.observeTrailVersions()
        .map { rows ->
            rows.associate { row ->
                HikeId(row.id) to TrailVersion(row.title, row.distanceMeters, row.routePointCount, row.lineRevision)
            }
        }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)

    private fun libraryInvalidation(hikeKeys: Flow<List<LibraryHikeKeyRow>>): Flow<Long> = combine(
        hikeKeys,
        hikeDao.observeRouteChunkCount(),
        walkCountChanges
    ) { _, _, _ ->
        totalsRevisionCounter.incrementAndGet()
    }

    override fun isCommittedRoute(hikeId: HikeId, revision: String): Boolean = routeCommits.matches(hikeId, revision)

    override fun isRouteSuperseded(hikeId: HikeId, revision: String): Boolean =
        routeCommits.superseded(hikeId, revision)

    override fun mayStartOnRoute(hikeId: HikeId, revision: String): Boolean = routeCommits.mayStart(hikeId, revision)

    override fun observeHike(hikeId: HikeId): Flow<Hike?> = combine(
        hikeDao.observeHikeWithRoute(hikeId.value),
        trailPointDao.observeByHikeId(hikeId.value),
        hikePhotoDao.observeByHikeId(hikeId.value)
    ) { hikeWithRoute, trailPoints, photos ->
        if (hikeWithRoute != null) routeCommits.awaitRestorePublication(hikeId)
        hikeWithRoute?.hike?.toDomain(hikeWithRoute.routeChunks, trailPoints, photos)
    }.flowOn(defaultDispatcher)

    override fun observeDisplayTitle(hikeId: HikeId): Flow<String?> =
        hikeDao.observeDisplayTitle(hikeId.value).distinctUntilChanged()

    override fun observeMapRoute(hikeId: HikeId): Flow<HikeMapRoute?> = hikeDao.observeMapRouteChunks(hikeId.value)
        .toMapRoute()
        .flowOn(defaultDispatcher)

    override fun observeLocalState(hikeId: HikeId): Flow<HikeLocalState?> =
        hikeLocalStateDao.observeByHikeId(hikeId.value)
            .map { entity ->
                val resolved = entity ?: localStateRepairer.repairIfMissing(hikeId.value)
                resolved?.toDomain()
            }
            .flowOn(defaultDispatcher)

    override fun observeWalks(hikeId: HikeId): Flow<List<HikeWalk>> = walkPersistenceStore.observeWalks(hikeId)

    override fun observeWalk(walkId: String): Flow<HikeWalk?> = walkPersistenceStore.observeWalk(walkId)

    override fun observeWalkWithHike(hikeId: HikeId, walkId: String): Flow<WalkWithHike?> =
        hikeWalkDao.observeWalkWithHike(hikeId.value, walkId)
            // Room has released the transaction here. Ignore unrelated writes before decoding the line.
            .distinctUntilChanged()
            .map { row ->
                row ?: return@map null
                val places = row.places.sortedWith(compareBy({ it.sortOrder }, { it.createdAtEpochMillis }))
                val photos = row.photos.sortedWith(compareBy({ it.capturedAtEpochMillis }, { it.id }))
                WalkWithHike(row.hike.toDomain(row.routeChunks, places, photos), row.walk.toDomain())
            }
            .flowOn(defaultDispatcher)

    override fun observeMissingCommunityPhotoCount(hikeId: HikeId): Flow<Int> =
        hikePhotoDao.observePendingCommonsPhotoCount(hikeId.value)

    override suspend fun importGpxBytes(
        bytes: ByteArray,
        fileName: String?,
        chooser: GpxTrackChooser
    ): GpxImportResult = gpxImportStore.importFile(bytes, fileName, chooser)

    override suspend fun importGpxUri(uriString: String, chooser: GpxTrackChooser): GpxImportResult =
        documentImporter.import(uriString, chooser)

    override suspend fun importIncomingGpxUri(
        uriString: String,
        requireGpxFileName: Boolean,
        chooser: GpxTrackChooser
    ): GpxImportResult = documentImporter.importIncoming(uriString, requireGpxFileName, chooser)

    // The provider's name only: a URI's last segment is often an ID (msf:1234) that means nothing to a hiker.
    override suspend fun documentDisplayName(uriString: String): String? = documentImporter.displayName(uriString)

    override suspend fun prepareGpxSave(hikeId: HikeId, requestId: String): Result<PreparedGpxSave> =
        withExportHike(hikeId) { gpxSaveSnapshots.prepare(it, requestId) }

    override suspend fun writePreparedGpxSave(requestId: String, uriString: String): Result<Unit> =
        gpxSaveSnapshots.write(requestId, uriString)

    override suspend fun discardPreparedGpxSave(requestId: String) = gpxSaveSnapshots.discard(requestId)

    override suspend fun deleteEmptyExportDocument(uriString: String) = photoFileIo.deleteUriIfEmpty(uriString)

    override suspend fun renameHike(hikeId: HikeId, draftTitle: String): Result<Unit> = writeResult {
        val failSave = shouldFailFirstSave()
        if (failSave) {
            return@writeResult Result.failure(IOException("Simulated rename failure"))
        }
        val existing = hikeDao.getHikeById(hikeId.value)
            ?: return@writeResult Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
        val displayTitle = existing.customName?.takeIf { it.isNotEmpty() } ?: existing.title
        when (val edit = HikeTitleEdit.of(draftTitle, displayTitle)) {
            HikeTitleEdit.Unchanged -> Result.success(Unit)
            is HikeTitleEdit.Renamed -> {
                hikeDao.updateCustomName(hikeId.value, edit.customName)
                Result.success(Unit)
            }
        }
    }

    override suspend fun updateRouteStyle(hikeId: HikeId, style: RouteStyleUpdate): Result<Unit> = writeResult {
        val failSave = shouldFailFirstSave()
        if (failSave) {
            return@writeResult Result.failure(IOException("Simulated style update failure"))
        }
        val updated = hikeDao.updateRouteStyle(
            hikeId = hikeId.value,
            tintHex = style.tintHex,
            routeBorderHex = style.routeBorderHex,
            routeWidthDp = style.clampedWidthDp,
            routeLinePatternId = style.linePattern.id
        )
        if (updated > 0) {
            Result.success(Unit)
        } else {
            Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
        }
    }

    override suspend fun saveTrailBreakdowns(
        hikeId: HikeId,
        expectedRouteRevision: String,
        breakdowns: HikeTrailBreakdowns
    ): Result<Boolean> = withContext(ioDispatcher) {
        if (breakdowns.isEmpty) return@withContext Result.success(false)
        runCatching {
            database.withTransaction {
                val existing = hikeDao.getHikeById(hikeId.value) ?: return@withTransaction false
                val chunks = hikeDao.getRouteChunks(hikeId.value)
                val currentRoute = RouteBlobCodec.decodeChunksOrEmpty(
                    chunks.sortedBy { it.chunkIndex }.map { it.chunkBlob }
                )
                if (TrailWalkRecord.routeRevision(currentRoute) != expectedRouteRevision) {
                    return@withTransaction false
                }
                val nextSurface = breakdowns.surface?.toStoredMeters()?.let(::encodeBreakdownMeters)
                    ?: existing.surfaceMetersJson
                val nextDifficulty = breakdowns.difficulty?.toStoredMeters()?.let(::encodeBreakdownMeters)
                    ?: existing.difficultyMetersJson
                hikeDao.updateTrailBreakdowns(hikeId.value, nextSurface, nextDifficulty) > 0
            }
        }
    }

    override suspend fun fillHikeElevation(hikeId: HikeId, samples: RouteHeightSamples): Result<Boolean> =
        withContext(ioDispatcher) {
            val failSave = shouldFailFirstSave()
            if (failSave) {
                return@withContext Result.failure(IOException("Simulated elevation fill save failure"))
            }
            runCatching {
                val existing = hikeDao.getHikeById(hikeId.value) ?: return@runCatching false
                if (existing.isRecording) return@runCatching false
                val prepared = prepareElevationFill(existing, hikeDao.getRouteChunks(existing.id), samples)
                    ?: return@runCatching false
                currentCoroutineContext().ensureActive()
                commitElevationFill(hikeId, samples, prepared)
            }
        }

    private suspend fun prepareElevationFill(
        existing: HikeEntity,
        chunks: List<HikeRouteChunkEntity>,
        samples: RouteHeightSamples
    ): PreparedElevationFill? = withContext(defaultDispatcher) {
        val route = RouteBlobCodec.decodeChunksOrEmpty(chunks.map { it.chunkBlob })
        if (!HikeElevationFill.needsHeights(route)) return@withContext null
        // Interpolation leaves the line untouched if any coordinate or pause boundary changed.
        val filledRoute = samples.interpolating(route)
        if (HikeElevationFill.needsHeights(filledRoute)) return@withContext null
        PreparedElevationFill(
            sourceChunks = chunks,
            stats = HikeRouteStatistics.from(existing.distanceMeters, filledRoute),
            filledElevationRevision = RouteElevationRevision.of(filledRoute),
            newChunks = RouteBlobCodec.encodeChunked(filledRoute).mapIndexed { index, blob ->
                HikeRouteChunkEntity(hikeId = existing.id, chunkIndex = index, chunkBlob = blob)
            }
        )
    }

    private suspend fun commitElevationFill(
        hikeId: HikeId,
        samples: RouteHeightSamples,
        prepared: PreparedElevationFill
    ): Boolean = withContext(NonCancellable + ioDispatcher) {
        val committed = database.withTransaction {
            val existing = hikeDao.getHikeById(hikeId.value) ?: return@withTransaction null
            if (existing.isRecording) return@withTransaction null
            val chunks = hikeDao.getRouteChunks(existing.id)
            // A symmetric reversal can change times and provenance without changing the geometry revision.
            // Rebuild from the edited points under the write lock only when the original chunks changed.
            val fill = if (sameRouteChunks(prepared.sourceChunks, chunks)) {
                prepared
            } else {
                prepareElevationFill(existing, chunks, samples) ?: return@withTransaction null
            }
            if (hikeDao.updateExistingHikeWithRoute(existing, fill.newChunks)) fill else null
        } ?: return@withContext false
        syncFilledElevationCacheIfUnchanged(hikeId, committed)
        true
    }

    private suspend fun syncFilledElevationCacheIfUnchanged(hikeId: HikeId, prepared: PreparedElevationFill) {
        val latest = hikeDao.getHikeById(hikeId.value) ?: return
        val latestChunks = hikeDao.getRouteChunks(latest.id)
        val latestElevationRevision = withContext(NonCancellable + defaultDispatcher) {
            val latestRoute = RouteBlobCodec.decodeChunksOrEmpty(
                latestChunks.sortedBy { it.chunkIndex }.map { it.chunkBlob }
            )
            RouteElevationRevision.of(latestRoute)
        }
        val currentChunks = hikeDao.getRouteChunks(latest.id)
        val stillMatches = latestElevationRevision == prepared.filledElevationRevision &&
            hikeDao.getHikeById(latest.id) != null &&
            sameRouteChunks(latestChunks, currentChunks)
        if (stillMatches) {
            localStateRepairer.upsertElevationMetricsBestEffort(
                hikeId = hikeId.value,
                climbMeters = prepared.stats.elevationGainMeters,
                descentMeters = prepared.stats.elevationLossMeters,
                elevationRouteRevision = prepared.filledElevationRevision
            )
        }
    }

    private fun sameRouteChunks(first: List<HikeRouteChunkEntity>, second: List<HikeRouteChunkEntity>): Boolean =
        first.size == second.size &&
            first.indices.all { index ->
                first[index].chunkIndex == second[index].chunkIndex &&
                    first[index].chunkBlob.contentEquals(second[index].chunkBlob)
            }

    private data class PreparedElevationFill(
        val sourceChunks: List<HikeRouteChunkEntity>,
        val stats: HikeRouteStatistics,
        val filledElevationRevision: String,
        val newChunks: List<HikeRouteChunkEntity>
    )

    override suspend fun loadRouteEditSources(hikeId: HikeId): RouteEditSources? =
        routeEditStore.loadRouteEditSources(hikeId)

    override suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        edited: EditedLine
    ): RouteEditOutcome = routeEditStore.applyRouteEdit(hikeId, expectedCurrentRoute, edited)

    override suspend fun revertRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>
    ): RouteEditOutcome = routeEditStore.revertRouteEdit(hikeId, expectedCurrentRoute)

    override suspend fun markRouteChecksLooked(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        expectedEdit: RouteEdit
    ): RouteEditOutcome = routeEditStore.markRouteChecksLooked(hikeId, expectedCurrentRoute, expectedEdit)

    override suspend fun setAutoFollowEnabled(
        hikeId: HikeId,
        enabled: Boolean,
        expectedGeneration: Long?
    ): Result<Unit> = writeResult {
        val missing = { Result.failure<Unit>(NoSuchElementException("Hike not found: ${hikeId.value}")) }
        routeCommits.withWalkGeneration(hikeId, expectedGeneration, missing) {
            if (hikeDao.updateAutoFollowEnabled(hikeId.value, enabled) > 0) Result.success(Unit) else missing()
        }
    }

    override suspend fun saveWalkInProgress(
        hikeId: HikeId,
        record: TrailWalkRecord?,
        mayCommit: (() -> Boolean)?
    ): Result<Unit> = if (record != null && mayCommit != null) {
        walkPersistenceStore.saveWalkInProgress(hikeId, record) {
            routeCommits.mayStart(hikeId, record.routeRevision) && mayCommit()
        }
    } else {
        walkPersistenceStore.saveWalkInProgress(hikeId, record, mayCommit)
    }

    override suspend fun updateWalkInProgress(record: TrailWalkRecord, expectedGeneration: Long?): Result<Unit> {
        val id = HikeId(record.hikeId)
        val stale = { Result.failure<Unit>(IllegalStateException("Walk’s hike deleted")) }
        return routeCommits.withWalkGeneration(id, expectedGeneration, stale) {
            walkPersistenceStore.saveWalkInProgress(id, record, mayCommit = null)
        }
    }

    override suspend fun getOpenWalksInProgress(): Result<List<TrailWalkRecord>> =
        walkPersistenceStore.getOpenWalksInProgress()

    override suspend fun finishWalk(
        record: TrailWalkRecord,
        endedAtEpochMillis: Long,
        reason: TrailWalkEndReason,
        expectedGeneration: Long?
    ): Result<HikeWalk?> = routeCommits.withWalkGeneration(
        HikeId(record.hikeId),
        expectedGeneration,
        stale = { Result.success(null) }
    ) {
        walkPersistenceStore.finishWalk(record, endedAtEpochMillis, reason)
    }

    override fun hikeGeneration(hikeId: HikeId): Long? = routeCommits.generation(hikeId)

    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> = writeResult {
        if (launchConfigHolder.current.value.refusesHikeDeletion) {
            return@writeResult Result.failure(IOException("Hike deletion refused by launch configuration"))
        }
        // A restore can reuse these photo IDs as soon as the cascade removes their rows.
        // Keep the snapshot and file cleanup together under the same lock as the restore.
        photoStore.withArchiveWrites {
            val photos = hikePhotoDao.getByHikeId(hikeId.value).map { it.toDomain() }
            // The screen that asked closes with the hike, and what is left of the hike still has to go.
            withContext(NonCancellable) {
                val deleted = routeCommits.write(
                    hikeId,
                    removed = { count: Int -> count > 0 },
                    afterRemoval = { localStateRepairer.deleteBestEffort(hikeId.value) }
                ) {
                    hikeDao.deleteHikeById(hikeId.value)
                }
                if (deleted > 0) {
                    if (routeCommits.generation(hikeId) == null) libraryLineStore.forget(hikeId)
                    photoStore.deleteFiles(photos)
                    Result.success(Unit)
                } else {
                    Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
                }
            }
        }
    }

    override suspend fun createOrClaimRecordingDraft(
        hikeId: HikeId,
        startedAtEpochMillis: Long,
        title: String
    ): Result<Hike> = recordingDraftStore.createOrClaimRecordingDraft(hikeId, startedAtEpochMillis, title)

    override suspend fun finalizeRecordingDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<FinalizedRecording> = finalizeRecordingDraft(
        hikeId,
        title,
        customName,
        startedAtEpochMillis,
        endedAtEpochMillis,
        prepared,
        beforeCommit = null
    )

    internal suspend fun finalizeRecordingDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording,
        beforeCommit: (suspend () -> Unit)?
    ): Result<FinalizedRecording> = recordingDraftStore.finalizeRecordingDraft(
        hikeId = hikeId,
        title = title,
        customName = customName,
        startedAtEpochMillis = startedAtEpochMillis,
        endedAtEpochMillis = endedAtEpochMillis,
        prepared = prepared,
        beforeCommit = beforeCommit
    )

    override suspend fun deleteRecordingDraft(hikeId: HikeId): Result<Unit> =
        recordingDraftStore.deleteRecordingDraft(hikeId)

    override suspend fun deleteOwnedOrphanedRecordingDrafts(exceptHikeId: HikeId?): Result<Int> =
        recordingDraftStore.deleteOwnedOrphanedRecordingDrafts(exceptHikeId)

    override suspend fun saveDrawnTrail(
        title: String,
        distanceMeters: Double,
        route: List<RouteCoordinate>,
        madeOnEpochMillis: Long,
        places: List<TrailPoint>,
        commonsPhotos: List<CommonsTrailPhoto>,
        hikeId: HikeId
    ): Result<Hike> = withContext(ioDispatcher) {
        if (route.size < 2) {
            return@withContext Result.failure(IllegalArgumentException("A drawn trail needs at least two points"))
        }
        val failSave = shouldFailFirstSave()
        if (failSave) {
            return@withContext Result.failure(IOException("Simulated drawn trail save failure"))
        }
        runCatching {
            gpxImportStore.persistDrawnTrail(
                title = title,
                distanceMeters = distanceMeters,
                route = route,
                madeOnEpochMillis = madeOnEpochMillis,
                places = places,
                hikeId = hikeId
            )
        }.onSuccess { hike -> keepDrawnTrailPhotos(hike, commonsPhotos) }
    }

    /**
     * Copies the Commons photos a drawn trail's line passes onto the hike just saved, through the
     * store a hike's first open copies Commons photos with, against the line as stored. Each copy
     * also records that Commons answered for the hike, so its first open does not ask again. One
     * that cannot be copied is left out: the hike is not owed it, and a hike left with none is
     * asked about on its first open like any other.
     */
    private suspend fun keepDrawnTrailPhotos(hike: Hike, photos: List<CommonsTrailPhoto>) {
        if (photos.isEmpty()) return
        val lineRevision = withContext(defaultDispatcher) { HikeCommonsPhotos.lineRevision(hike.route) }
        for (photo in photos.distinctBy(CommonsTrailPhoto::id)) {
            drawnTrailPhotoStore.addPhoto(hike.id, lineRevision, photo, permits = { true })
        }
    }

    override suspend fun hasStoredWatchWalk(hikeId: HikeId): Boolean = withContext(ioDispatcher) {
        hikeDao.hasStoredWatchWalk(hikeId.value)
    }

    override suspend fun saveWatchWalk(
        hikeId: HikeId,
        title: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<Hike?> = recordingDraftStore.saveWatchWalk(
        hikeId = hikeId,
        title = title,
        startedAtEpochMillis = startedAtEpochMillis,
        endedAtEpochMillis = endedAtEpochMillis,
        prepared = prepared
    )

    override suspend fun saveSharedHike(hike: SharedHike, hikeId: HikeId, dateEpochMillis: Long): Result<Hike?> =
        withContext(ioDispatcher) {
            if (shouldFailFirstSave()) {
                return@withContext Result.failure(IOException("Simulated shared hike save failure"))
            }
            runCatching { gpxImportStore.persistSharedHike(hike, hikeId.value, dateEpochMillis) }
        }

    override suspend fun addPlace(hikeId: HikeId, place: TrailPoint): Result<Boolean> =
        hikePlaceStore.addPlace(hikeId, place)

    override suspend fun editPlace(
        hikeId: HikeId,
        placeId: String,
        name: String,
        symbol: TrailPlaceSymbol?,
        note: String,
        coordinate: GeoCoordinate?
    ): Result<Boolean> = hikePlaceStore.editPlace(hikeId, placeId, name, symbol, note, coordinate)

    override suspend fun removePlace(hikeId: HikeId, placeId: String): Result<Unit> =
        hikePlaceStore.removePlace(hikeId, placeId)

    override suspend fun addCameraPhoto(
        hikeId: HikeId,
        rawBytes: ByteArray,
        capturedAtEpochMillis: Long?,
        coordinate: GeoCoordinate?,
        placeId: String?,
        saveToSystemLibrary: Boolean,
        photoId: String
    ): Result<HikePhoto> = hikePhotoImportStore.addCameraPhoto(
        hikeId = hikeId,
        rawBytes = rawBytes,
        capturedAtEpochMillis = capturedAtEpochMillis,
        coordinate = coordinate,
        placeId = placeId,
        saveToSystemLibrary = saveToSystemLibrary,
        photoId = photoId
    )

    override suspend fun addPickedPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        assetLocalIdentifier: String?,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?,
        photoId: String
    ): Result<HikePhoto> = hikePhotoImportStore.addPickedPhoto(
        hikeId = hikeId,
        bytes = bytes,
        assetLocalIdentifier = assetLocalIdentifier,
        fallbackCoordinate = fallbackCoordinate,
        placeId = placeId,
        photoId = photoId
    )

    override suspend fun addPickedPhotoUri(
        hikeId: HikeId,
        uriString: String,
        fallbackCoordinate: GeoCoordinate?,
        placeId: String?
    ): Result<HikePhoto> = hikePhotoImportStore.addPickedPhotoUri(
        hikeId = hikeId,
        uriString = uriString,
        fallbackCoordinate = fallbackCoordinate,
        placeId = placeId
    )

    override suspend fun addPickedPhotoUris(
        hikeId: HikeId,
        uriStrings: List<String>,
        placeId: String?,
        fallbackCoordinate: suspend () -> GeoCoordinate?,
        shouldContinue: () -> Boolean
    ): List<Result<HikePhoto>> = hikePhotoImportStore.addPickedPhotoUris(
        hikeId = hikeId,
        uriStrings = uriStrings,
        placeId = placeId,
        fallbackCoordinate = fallbackCoordinate,
        shouldContinue = shouldContinue
    )

    override suspend fun addDiscoveredPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        match: LibraryPhotoMatch,
        expectedPlanFingerprint: Long
    ): Result<HikePhoto?> = hikePhotoImportStore.addDiscoveredPhoto(
        hikeId = hikeId,
        bytes = bytes,
        match = match,
        expectedPlanFingerprint = expectedPlanFingerprint
    )

    override suspend fun removePhoto(hikeId: HikeId, photoId: String): Result<Unit> =
        hikePhotoImportStore.removePhoto(hikeId, photoId)

    override suspend fun readPhotoBytes(photo: HikePhoto): ByteArray? = photoStore.readOriginalBytes(photo)

    override suspend fun readPhotoThumbnailBytes(photo: HikePhoto): ByteArray? =
        photoStore.readOrBuildThumbnailBytes(photo)

    override suspend fun hasPhotoFile(photo: HikePhoto): Boolean = photoStore.hasOriginalFile(photo)

    override suspend fun prepareSharePhotoFile(
        hikeTitle: String,
        positionOneBased: Int,
        photo: HikePhoto
    ): Result<PreparedSharePhoto> = hikePhotoImportStore.prepareSharePhotoFile(hikeTitle, positionOneBased, photo)

    override suspend fun prepareHikeArchiveFileName(
        hikeId: HikeId,
        allowedMissingPhotoIds: Set<String>
    ): Result<HikeArchiveSavePlan> = withExportHike(hikeId) {
        hikePhotoImportStore.prepareHikeArchiveFileName(it, allowedMissingPhotoIds)
    }

    override suspend fun exportHikeArchiveToUri(
        hikeId: HikeId,
        uriString: String,
        allowedMissingPhotoIds: Set<String>,
        requiredPhotoIds: Set<String>
    ): Result<Unit> = withExportHike(hikeId, uriString) { hike ->
        hikePhotoImportStore.exportHikeArchiveToUri(hike, uriString, allowedMissingPhotoIds, requiredPhotoIds)
    }

    override suspend fun prepareShareFile(
        hikeId: HikeId,
        format: HikeExportFormat,
        allowedMissingPhotoIds: Set<String>
    ): Result<PreparedShareFile> = withExportHike(hikeId) {
        hikePhotoImportStore.prepareShareFile(it, format, allowedMissingPhotoIds)
    }

    override suspend fun discardPreparedHikeShare(prepared: PreparedShareFile) =
        hikePhotoImportStore.discardPreparedHikeShare(prepared)

    override suspend fun prepareGpxShareFile(exported: ExportedGpx): Result<PreparedShareFile> =
        hikePhotoImportStore.prepareGpxShareFile(exported)

    /** What [write] answers, or the database's refusal of it (a full disk), for the screen to say. */
    private suspend fun <T> writeResult(write: suspend () -> Result<T>): Result<T> = withContext(ioDispatcher) {
        try {
            write()
        } catch (refused: SQLException) {
            Result.failure(refused)
        }
    }

    /** Read one version of the hike, then validate the exact line going into the file outside Room. */
    private suspend fun <T> withExportHike(
        hikeId: HikeId,
        destination: String? = null,
        block: suspend (Hike) -> Result<T>
    ): Result<T> {
        val hike = readExportHike(hikeId.value).getOrElse { failure ->
            if (destination != null) deleteEmptyExportDocument(destination)
            return Result.failure(failure)
        }
        return block(hike)
    }

    private suspend fun readExportHike(id: String): Result<Hike> = withContext(defaultDispatcher) {
        try {
            val rows = database.withTransaction {
                val hike = hikeDao.getHikeById(id) ?: return@withTransaction null
                ExportRows(
                    hike = hike,
                    chunks = hikeDao.getRouteChunks(id),
                    places = trailPointDao.getByHikeId(id),
                    photos = hikePhotoDao.getByHikeId(id)
                )
            } ?: return@withContext Result.failure(NoSuchElementException("Hike not found: $id"))
            val route = decodeCurrentRouteForExport(rows.hike.routePointCount, rows.chunks)
                ?: return@withContext Result.failure(HikeExportReadException())
            Result.success(rows.hike.toDomainWithRoute(route, rows.places, rows.photos))
        } catch (failure: SQLException) {
            Result.failure(HikeExportReadException(failure))
        }
    }

    private class ExportRows(
        val hike: HikeEntity,
        val chunks: List<HikeRouteChunkEntity>,
        val places: List<TrailPointEntity>,
        val photos: List<HikePhotoEntity>
    )

    override suspend fun measurePhotoStorageBytes(): Long = hikePhotoImportStore.measurePhotoStorageBytes()

    override suspend fun reclaimOrphanedPhotos(): Result<Int> {
        gpxSaveSnapshots.sweepExpired()
        return hikePhotoImportStore.reclaimOrphanedPhotos()
    }

    override suspend fun saveCustomHikeOrder(orderedIds: List<HikeId>): Result<Unit> =
        libraryMetricsStore.saveCustomHikeOrder(orderedIds)

    override suspend fun importCommunityTrail(
        listing: CommunityListing,
        route: List<RouteCoordinate>,
        commonsPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityImportOutcome> = communityImportStore.importTrail(listing, route, commonsPhotos)

    override suspend fun retryCommunityPhotoImport(
        hikeId: HikeId,
        stagedPhotos: List<CommonsTrailPhoto>
    ): Result<CommunityPhotoCopyResult> = communityImportStore.retryPhotoImport(hikeId, stagedPhotos)

    override suspend fun clearCustomHikeOrder(): Result<Unit> = libraryMetricsStore.clearCustomHikeOrder()

    override suspend fun validateElevationMetrics(hikeIds: List<HikeId>): Result<Boolean> =
        libraryMetricsStore.validateElevationMetrics(hikeIds)

    override suspend fun computeLibraryTotals(asOfEpochMillis: Long, zoneId: ZoneId): Result<LibraryTotals> =
        libraryMetricsStore.computeLibraryTotals(asOfEpochMillis, zoneId)

    override suspend fun computeLibraryHistory(asOfEpochMillis: Long, zoneId: ZoneId): Result<LibraryHistory> =
        libraryMetricsStore.computeLibraryHistory(asOfEpochMillis, zoneId)

    override suspend fun seedFixtureIfConfigured(): HikeId? {
        val config = launchConfigHolder.current.value
        val shouldSeed = hasSeededFixture.compareAndSet(false, true)
        val fixtureName = config.importedGpxFixtureName
        val loaded = if (fixtureName != null && shouldSeed) {
            bundledGpxFixtureSource.loadFixture(fixtureName)
        } else {
            null
        }
        val importedId = loaded?.let { (fileName, bytes) ->
            (importGpxBytes(bytes, fileName) as? GpxImportResult.Success)?.importedHikes?.firstOrNull()?.id
        }
        if (shouldSeed && (config.seedHikeCount > 0 || config.seedNearbyTrails)) {
            libraryMetricsStore.seedLibraryFixtures(config)
        }
        if (importedId != null) {
            val hike = observeHike(importedId).first()
            if (hike != null && config.seedWalkPresetName == WalkPersistenceStore.SEED_WALK_HALF_LOOP) {
                val walk = WalkPersistenceStore.buildHalfLoopSeedWalk(
                    hikeId = importedId,
                    routeDistanceMeters = hike.distanceMeters,
                    routeRevision = TrailWalkRecord.routeRevision(hike.route),
                    nowEpochMillis = clock.now().toEpochMilli()
                )
                walkPersistenceStore.seedWalk(walk)
            }
            if (hike != null && config.seedPhotoCount > 0) {
                hikePhotoImportStore.seedPhotosForHike(
                    hike = hike,
                    count = config.seedPhotoCount,
                    omitFiles = config.omitSeededPhotoFiles
                )
            }
        }
        return importedId
    }
}
