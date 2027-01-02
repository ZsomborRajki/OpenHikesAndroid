package app.openhikes.feature.hikes

import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteTableLockedException
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.ControlSaveOutcome
import app.openhikes.core.common.ControlSaves
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.HikeArchivePhotosUnavailableException
import app.openhikes.core.common.photos.HikeArchiveTooLargeException
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.common.walkWasEndedAndSaved
import app.openhikes.core.data.DriveLibraryChanges
import app.openhikes.core.data.HikeCommonsPhotoSearch
import app.openhikes.core.data.HikeExportReadException
import app.openhikes.core.data.HikeExportSnapshotExpiredException
import app.openhikes.core.data.HikeLinkRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.PreparedShareFile
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WatchTrailSender
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.RouteShadingState
import app.openhikes.core.map.TrailFollowClaim
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.ElevationChartShade
import app.openhikes.core.model.ElevationChartShading
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeElevationFill
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeTrailAnalysis
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.LiveTrailAnchor
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.model.OfflineRouteCoverage
import app.openhikes.core.model.OfflineRouteCoverageCalculator
import app.openhikes.core.model.OrderedHikePhotos
import app.openhikes.core.model.PhotoTrailAnchor
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteSegment
import app.openhikes.core.model.RouteSegments
import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPointSource
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.samplesOf
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.hapticsOnChange
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.permission.PreciseLocationRequests
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Scoped ViewModel for [HikeDetailRoute] managing off-main route profile preparation,
 * trail-following lifecycle, walk history, map selection/bounds claims, scrub highlight
 * isolation, rename, sharing and saving its GPX or photo archive, and delete.
 */
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = HikeDetailViewModel.Factory::class)
class HikeDetailViewModel @AssistedInject constructor(
    @Assisted rawHikeId: String,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val offlineCountryRepository: OfflineCountryRepository,
    private val trailWalkController: TrailWalkController,
    private val recordingController: RecordingController,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val routeHighlightState: RouteHighlightState,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    private val photoCaptureController: PhotoCaptureController,
    private val addPlaceRequestRelay: AddPlaceRequestRelay,
    trailPointSource: TrailPointSource,
    private val trailGraphProvider: TrailGraphProvider,
    private val routeElevationSource: RouteElevationSource,
    hikeCommonsPhotoSearch: HikeCommonsPhotoSearch,
    private val launchConfigHolder: LaunchConfigHolder,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    watchTrailSender: WatchTrailSender,
    hikeLinks: HikeLinkRepository,
    private val photoPinWords: PhotoPinWords,
    private val appReviewPrompt: AppReviewPrompt,
    private val keptTileStore: KeptTileStore,
    savedState: SavedStateHandle,
    mapFocusGate: MapFocusGate = MapFocusGate(),
    routeShadingState: RouteShadingState = RouteShadingState(),
    libraryStorage: LibraryStorage = LibraryStorage.Durable,
    private val driveChanges: DriveLibraryChanges = DriveLibraryChanges()
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(rawHikeId: String): HikeDetailViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)

    private val routeKey = HikeDetailRoute(hikeId)
    private val watchSend = HikeWatchSend(hikeId, watchTrailSender, viewModelScope)

    /** *Send to Watch*, apart from [uiState] so a watch coming into reach redraws only its button. */
    val watchSendControl = HikeWatchSendControl(watchSend.state, watchSend::send)
    private val linkRequest = HikeLinkRequest(hikeId, hikeLinks, viewModelScope)

    /** *Share Link* and *Stop Sharing Link*, apart from [uiState] so a link redraws only its menu. */
    val linkControl = HikeLinkControl(linkRequest.state, linkRequest)
    private val hasAutoFitted = AtomicBoolean(false)

    private var renameGuard: AutoCloseable? = null
    private val isRenamingState = MutableStateFlow(false)
    private val titleDraftState = MutableStateFlow("")

    /** Only the rename field observes the draft. Typing never rebuilds the hike and its route. */
    val titleDraft: StateFlow<String> = titleDraftState.asStateFlow()
    private val showDeleteDialogState = MutableStateFlow(false)
    private val actionErrorState = MutableStateFlow(ActionErrorState())
    private val saveRequests = HikeSaveRequests(hikeId, savedState)
    internal val saveRequest = saveRequests.request
    private var saveWrite: Job? = null
    private val archivePhotosPromptState = MutableStateFlow<HikeArchivePhotosPrompt?>(null)
    private val pendingOversizedGpx = MutableStateFlow<PendingOversizedGpx?>(null)
    private val exportSuccessState = MutableStateFlow(false)
    private val isPreparingDocumentState = MutableStateFlow(false)
    private val shareState = MutableStateFlow(HikeShareState())
    private var archiveSavePlan: ArchiveSavePlan? = null
    private val showOfflineDialogState = MutableStateFlow(false)
    private val selectedTabState = MutableStateFlow(HikeDetailTab.DETAILS)
    private val showEndWalkDialogState = MutableStateFlow(false)
    private val showEndWalkRefusedDialogState = MutableStateFlow(false)
    private val showStartWalkRefusedDialogState = MutableStateFlow(false)

    /** The Start Hike or Resume Hike tap that waits for Android's answer about location. */
    internal val locationRequests = PreciseLocationRequests(savedState) {
        mapFocusGate.claim(underWay = null).let { token -> { mapFocusGate.holds(token, underWay = null) } }
    }

    // A generation identifies a hike only in this process. A Start survives rotation in this
    // ViewModel, but only Resume has a durable walk key to check after process recreation.
    private var pendingWalk: HikeWalkAction.ToggleWalk? = null
    private val scrubDistanceState = MutableStateFlow(0.0)
    private val pendingOpenPlaceIdState = MutableStateFlow<String?>(null)
    private val pendingAddPlaceCoordinateState = MutableStateFlow<GeoCoordinate?>(null)
    internal val haptics = merge(
        pendingOpenPlaceIdState.hapticsOnChange(InteractionHaptic.TARGET_HIT),
        pendingAddPlaceCoordinateState.hapticsOnChange(InteractionHaptic.PIN_DROPPED),
        watchSend.haptics
    )
    private val pendingOpenPhotoIdState = MutableStateFlow<String?>(null)
    private val isReadingElevationState = MutableStateFlow(false)
    private val isRetryingCommunityPhotosState = MutableStateFlow(false)

    /** The 12/24-hour clock the photo pins announce their times on, as the route last saw it. */
    private val clockPreferenceState = MutableStateFlow(photoPinWords.is24HourClock())
    private var askedEndWalkKey: AskedWalkKey? = null

    @Volatile
    private var activeElevationRequestToken: Long = 0L

    @Volatile
    private var latestData: PreparedDetailData? = null
    private val latestProfile: RouteProfile? get() = latestData?.profile

    @Volatile
    private var latestTintHex: String = ""

    /**
     * Whether the tracker has been stood on the trail, by a touch on the graph or the follow
     * marker, so the map's pin belongs under it whenever this screen owns the map.
     */
    private var showsPin = false
    private var followPinRevision: String? = null

    /** This screen's hold on the map's pin, so a covered screen never moves a pin placed above it. */
    private val pin = routeHighlightState.pin()

    val scrubDistanceMeters: StateFlow<Double> = scrubDistanceState.asStateFlow()
    val walkProgress: StateFlow<TrailWalkProgressState> = trailWalkController.progressState

    private val commonsPhotoQuestion = HikeCommonsPhotoQuestion(hikeId, hikeCommonsPhotoSearch, viewModelScope)

    private val pinSaves = ControlSaves(applicationScope, controls = setOf(HikeControl.PLACE_PINS))

    // A replacement row gets its own requests, confirmations and failures. Even a successful
    // reply from an old application-scope writer can then only update the old control.
    private inner class FollowControl(val generation: Long?) {
        val saves = ControlSaves(applicationScope, controls = setOf(HikeControl.FOLLOW_TRAIL))
    }

    private data class FollowUi(
        val generation: Long?,
        val failed: Map<HikeControl, Long>,
        val shown: Map<HikeControl, Boolean>
    )

    private val followControl = MutableStateFlow(FollowControl(hikeRepository.hikeGeneration(hikeId)))
    private val followUi = followControl.flatMapLatest { control ->
        combine(control.saves.failedRequests, control.saves.shownValues) { failed, shown ->
            FollowUi(control.generation, failed, shown)
        }
    }

    // ControlSaves owns the single cold read and restarts it after a successful Follow save.
    // Only the other consumers get replay, so an old snapshot can never confirm a new save.
    private val snapshots =
        MutableSharedFlow<DetailSnapshot?>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val hikeFlow = snapshots.map { it?.hike }

    // One observer at a time. If a deleted ID returns during this collection, restart it
    // once for the new row. Even a buffered Room emission can belong to the previous one.
    private fun observeSnapshots(control: FollowControl) = flow {
        hikeRepository.observeHike(hikeId)
            .takeWhile {
                val current = hikeRepository.hikeGeneration(hikeId)
                if (current != null && current != control.generation) {
                    followControl.compareAndSet(control, FollowControl(current))
                    false
                } else {
                    true
                }
            }
            .collect { hike -> emit(hike?.let { DetailSnapshot(it, control.generation) }) }
    }

    // Check snapshot identity in constant time on Main, including when Back replays a prepared line.
    private fun isCurrent(prepared: PreparedHike?): Boolean = prepared?.snapshot === snapshots.replayCache.lastOrNull()

    // Keep the hike and its profile together. An edit must never attach the new line with the
    // old profile, even if Back reveals this screen while the line is being measured.
    private val preparedHikeFlow = flow {
        var previous: PreparedHike? = null
        snapshots.collect { snapshot ->
            previous = snapshot?.let { prepareHike(it, previous) }
            emit(previous)
        }
    }.flowOn(defaultDispatcher)
        .filter(::isCurrent)
        .onEach { prepared ->
            latestTintHex = prepared?.hike?.tintHex.orEmpty()
            latestData = prepared?.data
            if (followPinRevision != null && followPinRevision != latestData?.routeRevision) clearFollowPin()
            val bounds = prepared?.data?.profile?.boundingBox
            if (bounds != null && hasAutoFitted.compareAndSet(false, true)) {
                mapClaimCoordinator.requestOpeningCameraCommand(routeKey, fitBounds(bounds))
            }
        }
        .shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

    private val trailFollow = TrailFollowClaim(
        publishIfPresent = ::publishTrailIfPresent,
        release = { trailWalkController.detachForegroundHike(hikeId) }
    )

    private fun publishTrailIfPresent(): Boolean {
        // An empty replay is still loading. Room's null can precede removal of the screen.
        val observed = snapshots.replayCache
        if (observed.isNotEmpty() && observed.last() == null) return false
        // Back can reveal this entry after an edit was read but before its profile is ready.
        val prepared = preparedHikeFlow.replayCache.lastOrNull()
        if (prepared != null && prepared.snapshot === observed.lastOrNull()) {
            trailWalkController.attachForegroundHike(prepared.hike, prepared.data.profile, prepared.snapshot.generation)
        } else {
            trailWalkController.selectForegroundHike(hikeId)
        }
        return true
    }

    private fun prepareHike(snapshot: DetailSnapshot, previous: PreparedHike?): PreparedHike {
        val hike = snapshot.hike
        val route = hike.route
        val distanceMeters = hike.distanceMeters
        val sameLine = previous?.takeIf { it.hike.route == route }
        if (sameLine != null && sameLine.hike.distanceMeters == distanceMeters) {
            return PreparedHike(snapshot, sameLine.data)
        }
        val statistics = HikeRouteStatistics.from(distanceMeters, route)
        val segments = RouteSegments.segments(route, distanceMeters)
        val data = sameLine?.data?.copy(statistics = statistics, segments = segments) ?: PreparedDetailData(
            profile = RouteProfile.from(route),
            shape = RouteShape.of(route),
            statistics = statistics,
            segments = segments,
            routeRevision = TrailWalkRecord.routeRevision(route),
            elevationRevision = RouteElevationRevision.of(route)
        )
        return PreparedHike(snapshot, data)
    }

    /**
     * The line as prepared, and the colours the map draws it in for the chart: none while *Color By*
     * is off, and none from an edit until the map has measured the new line.
     */
    private val preparedAndShadesFlow = combine(preparedHikeFlow, routeShadingState.shading) { entry, shading ->
        val prepared = entry?.data
        val chartShading = shading
            ?.takeIf { prepared != null && it.describes(hikeId, prepared.routeRevision, prepared.elevationRevision) }
            ?.let { measured ->
                ElevationChartShading(
                    coloring = measured.coloring,
                    shades = measured.stretches.map { ElevationChartShade(meters = it.meters, shade = it.shade) }
                )
            }
        entry to chartShading
    }.distinctUntilChanged()

    private val editUiStateFlow = combine(
        isRenamingState,
        showDeleteDialogState,
        combine(actionErrorState, pinSaves.failedRequests, pinSaves.shownValues, ::Triple),
        combine(
            combine(exportSuccessState, archivePhotosPromptState, pendingOversizedGpx, ::Triple),
            shareState,
            combine(
                isPreparingDocumentState,
                isReadingElevationState,
                commonsPhotoQuestion.isSearching,
                ::Triple
            )
        ) {
                (success, archivePrompt, oversizedGpx),
                share,
                (preparingDocument, readingElevation, searchingCommons)
            ->
            ExportAndElevationTransient(
                archivePhotosPrompt = archivePrompt,
                gpxLimitPrompt = oversizedGpx?.target,
                exportSuccess = success,
                isPreparingDocument = preparingDocument,
                share = share,
                isReadingElevation = readingElevation,
                isSearchingCommonsPhotos = searchingCommons
            )
        }
    ) { isRenaming, showDelete, (error, failedControls, shownControls), exportTransient ->
        TransientDetailState(
            isRenaming = isRenaming,
            showDeleteDialog = showDelete,
            actionError = error.error,
            failureCount = error.failureCount,
            failedControlSaves = failedControls,
            shownControlValues = shownControls,
            archivePhotosPrompt = exportTransient.archivePhotosPrompt,
            gpxLimitPrompt = exportTransient.gpxLimitPrompt,
            exportSuccess = exportTransient.exportSuccess,
            isPreparingDocument = exportTransient.isPreparingDocument,
            share = exportTransient.share,
            isReadingElevation = exportTransient.isReadingElevation,
            isSearchingCommonsPhotos = exportTransient.isSearchingCommonsPhotos
        )
    }

    private val walkSectionStateFlow = combine(
        selectedTabState,
        hikeRepository.observeWalks(hikeId),
        trailWalkController.sessionState,
        recordingController.state.map { it.isActive }.distinctUntilChanged(),
        combine(
            showEndWalkDialogState,
            showEndWalkRefusedDialogState,
            showStartWalkRefusedDialogState,
            ::WalkDialogs
        )
    ) { tab, walks, session, isRecording, dialogs ->
        WalkSectionState(
            selectedTab = tab,
            walks = walks,
            session = session,
            isRecordingActive = isRecording,
            dialogs = dialogs
        )
    }

    private val routeCoverageFlow = combine(
        hikeFlow.map { it?.route }.distinctUntilChanged(),
        offlineCountryRepository.state.map { it.catalogRevision to it.coverageCountries }.distinctUntilChanged()
    ) { route, (_, countries) ->
        if (route.isNullOrEmpty() || countries.isEmpty()) {
            OfflineRouteCoverage()
        } else {
            OfflineRouteCoverageCalculator.compute(route, countries)
        }
    }.flowOn(defaultDispatcher)

    private val placeRowsFlow = hikeFlow
        .map { hike -> hike?.let { it.places to it.route } }
        .distinctUntilChanged()
        .mapLatest { pair ->
            if (pair == null) {
                emptyList()
            } else {
                TrailPlaceOrder.ordered(pair.first, pair.second)
            }
        }
        .flowOn(defaultDispatcher)

    private val photosSummaryFlow = combine(
        hikeFlow.map { hike -> hike?.let { it.photos to it.route } }.distinctUntilChanged(),
        hikeRepository.observeWalks(hikeId).distinctUntilChanged()
    ) { hikePair, walks ->
        if (hikePair == null) {
            PhotosSectionBundle()
        } else {
            val ordered = OrderedHikePhotos.from(hikePair.first)
            val canMatch = HikePhotoSearchPlan.canMatchPhotos(hikePair.second, walks)
            PhotosSectionBundle(
                orderedPhotos = ordered.photos,
                anchoredCount = ordered.anchoredCount,
                canMatchPhotos = canMatch
            )
        }
    }.flowOn(defaultDispatcher)

    private val photosSectionFlow = combine(
        photosSummaryFlow,
        hikeRepository.observeMissingCommunityPhotoCount(hikeId).distinctUntilChanged(),
        isRetryingCommunityPhotosState
    ) { summary, missingCount, isRetrying ->
        summary.copy(missingCommunityPhotoCount = missingCount, isRetryingCommunityPhotos = isRetrying)
    }

    private val placesBundleFlow = combine(
        placeRowsFlow,
        pendingOpenPlaceIdState,
        pendingAddPlaceCoordinateState,
        photosSectionFlow,
        pendingOpenPhotoIdState
    ) { rows, pendingPlaceId, pendingAddCoord, photosSummary, pendingPhotoId ->
        PlacesSectionBundle(
            rows = rows,
            pendingOpenPlaceId = pendingPlaceId,
            pendingAddPlaceCoordinate = pendingAddCoord,
            photosSummary = photosSummary,
            pendingOpenPhotoId = pendingPhotoId
        )
    }

    private val offlineAndWalkFlow = combine(
        routeCoverageFlow,
        offlineCountryRepository.state,
        showOfflineDialogState,
        walkSectionStateFlow,
        placesBundleFlow
    ) { coverage, repoState, showDialog, walkState, placesBundle ->
        OfflineAndWalkBundle(
            coverage = coverage,
            repoState = repoState,
            showOfflineDialog = showDialog,
            walkState = walkState,
            placesBundle = placesBundle
        )
    }

    private val settingsKeptTilesAndStorage = combine(
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) {
                emit(UserSettings())
            } else {
                throw exception
            }
        },
        keptTileStore.usage,
        libraryStorage.unavailability(),
        ::Triple
    )

    val uiState: StateFlow<HikeDetailUiState> = combine(
        preparedAndShadesFlow,
        settingsKeptTilesAndStorage,
        editUiStateFlow,
        offlineAndWalkFlow,
        followUi
    ) { (entry, chartShading), (settings, keptTileUsage, isLibraryUnavailable), transient, bundle, follow ->
        // The prepared route and the switch can reach combine in either order.
        val currentFollow = follow.takeIf { entry != null && it.generation == entry.snapshot.generation }
        val hike = entry?.hike
        val prepared = entry?.data
        HikeDetailUiState(
            hikeId = hikeId,
            hike = hike,
            hikeGeneration = entry?.snapshot?.generation,
            profile = prepared?.profile,
            chartShading = chartShading,
            shape = prepared?.shape,
            statistics = prepared?.statistics,
            routeSegments = prepared?.segments.orEmpty(),
            distanceUnit = settings.distanceUnit,
            driveSyncEnabled = settings.driveSyncEnabled,
            offlineCoverage = buildOfflineCoverageState(
                coverage = bundle.coverage,
                repoState = bundle.repoState,
                settings = settings,
                showDialog = bundle.showOfflineDialog
            ),
            selectedTab = bundle.walkState.selectedTab,
            walks = bundle.walkState.walks,
            walkSession = bundle.walkState.session,
            isRecordingActive = bundle.walkState.isRecordingActive,
            showEndWalkDialog = bundle.walkState.dialogs.showEndWalkDialog,
            showEndWalkRefusedDialog = bundle.walkState.dialogs.showEndWalkRefusedDialog,
            showStartWalkRefusedDialog = bundle.walkState.dialogs.showStartWalkRefusedDialog,
            isLoaded = true,
            isLibraryUnavailable = isLibraryUnavailable,
            isRenaming = transient.isRenaming,
            showDeleteDialog = transient.showDeleteDialog,
            actionError = transient.actionError,
            failureCount = transient.failureCount,
            failedControlSaves = transient.failedControlSaves + currentFollow?.failed.orEmpty(),
            shownControlValues = transient.shownControlValues + currentFollow?.shown.orEmpty(),
            archivePhotosPrompt = transient.archivePhotosPrompt,
            gpxLimitPrompt = transient.gpxLimitPrompt,
            exportSuccess = transient.exportSuccess,
            isPreparingDocument = transient.isPreparingDocument,
            share = transient.share,
            orderedPhotos = bundle.placesBundle.photosSummary.orderedPhotos,
            anchoredPhotoCount = bundle.placesBundle.photosSummary.anchoredCount,
            canMatchPhotos = bundle.placesBundle.photosSummary.canMatchPhotos,
            missingCommunityPhotoCount = bundle.placesBundle.photosSummary.missingCommunityPhotoCount,
            isRetryingCommunityPhotos = bundle.placesBundle.photosSummary.isRetryingCommunityPhotos,
            pendingOpenPhotoId = bundle.placesBundle.pendingOpenPhotoId,
            placeRows = bundle.placesBundle.rows,
            showsPlacePins = transient.shownControlValues[HikeControl.PLACE_PINS] ?: settings.showsPlacePins,
            canSearchPlaces = trailPointSource.isAvailable && (hike?.route?.size ?: 0) > 1,
            pendingOpenPlaceId = bundle.placesBundle.pendingOpenPlaceId,
            pendingAddPlaceCoordinate = bundle.placesBundle.pendingAddPlaceCoordinate,
            surfaceBreakdown = hike?.surfaceBreakdown,
            difficultyBreakdown = hike?.difficultyBreakdown,
            isReadingElevation = transient.isReadingElevation,
            isSearchingCommonsPhotos = transient.isSearchingCommonsPhotos,
            mapChrome = MapStyleCatalog.style(settings.mapStyleId).chrome,
            keptTiles = HikeKeptTilesState(
                tileCount = keptTileUsage.tileCount(hikeId),
                bytes = keptTileUsage.bytes(hikeId),
                isSaving = settings.autoSaveTilesEnabled &&
                    MapStyleCatalog.style(settings.mapStyleId).keepsBrowsedTiles,
                isAtCap = keptTileUsage.isAtCap(hikeId)
            )
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = HikeDetailUiState(hikeId = hikeId)
    )

    // Declared ahead of init, which hands it to the map before the hike's places have been read.
    private val placesInteractionHandler = object : TrailPlacesMapInteractionHandler {
        override fun onTapPlacePin(placeId: String) {
            pendingOpenPlaceIdState.value = placeId
        }

        override fun onLongPressMap(coordinate: GeoCoordinate) {
            pendingAddPlaceCoordinateState.value = coordinate
        }
    }

    // A cached hike can publish pins synchronously when init starts observing photos.
    private val photosInteractionHandler = object : TrailPhotosMapInteractionHandler {
        override fun onTapPhotoPin(pinId: String) {
            trailPhotosOverlayState.togglePin(routeKey, pinId)
        }

        override fun onTapPhotoCallout(photoId: String) {
            trailPhotosOverlayState.closeCallout(routeKey)
            pendingOpenPhotoIdState.value = photoId
        }

        override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? =
            hikeRepository.readPhotoThumbnailBytes(photo)
    }

    init {
        viewModelScope.launch { keptTileStore.load() }
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                selectedHikeId = hikeId,
                trailFollow = trailFollow
            )
        )
        // The map takes a long press as soon as the screen is there; the pins follow once the
        // hike's places and the place-pin setting have been read.
        publishPlacesClaim(pins = emptyList())
        photoCaptureController.registerSubject(
            PhotoCaptureSubject(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                hikeId = hikeId,
                placeId = null,
                anchorProvider = { resolvePhotoAnchorCoordinate() }
            )
        )
        observePhotoPins()
        observeMapOwnership()
        observeStoredControlValues()
        observeTrailBreakdowns()
        observeElevationFill()
        observeCommonsPhotos()
        viewModelScope.launch {
            val snapshot = offlineCountryRepository.state.value
            if (snapshot.listPhase == OfflineListPhase.IDLE && snapshot.coverageCountries.isEmpty()) {
                offlineCountryRepository.refreshCatalog()
            }
        }
        viewModelScope.launch {
            preparedHikeFlow.filter(::isCurrent).collect { mapClaimCoordinator.refreshTrail(trailFollow) }
        }
        viewModelScope.launch {
            combine(
                preparedHikeFlow.map { it?.data?.routeRevision }.distinctUntilChanged(),
                followControl.flatMapLatest { it.saves.storedValue(HikeControl.FOLLOW_TRAIL) },
                trailWalkController.progressState
                    .map { progress ->
                        if (progress.followMarkerHikeId == hikeId) {
                            progress.followMarkerRouteRevision to progress.followMarkerDistanceMeters
                        } else {
                            null
                        }
                    }
                    .distinctUntilChanged()
            ) { revision, autoFollow, marker ->
                // Back may restore the saved line before this detail has measured it. Keep the
                // distance pending until its own profile arrives, even without another fix.
                // Turning Follow off keeps the tracker where the hiker left it. While it
                // is on, a withdrawn projection clears only a pin placed by Follow.
                if (autoFollow == true && revision != null) marker ?: (null to null) else null
            }.collect { marker ->
                marker?.let { (revision, distance) -> followMarker(revision, distance) }
            }
        }
        viewModelScope.launch {
            combine(
                hikeFlow.map { it?.places.orEmpty() }.distinctUntilChanged(),
                userSettingsRepository.userSettings
                    .catch { exception ->
                        if (exception is IOException) emit(UserSettings()) else throw exception
                    }
                    .map { it.showsPlacePins }
                    .distinctUntilChanged()
            ) { places, showsPins ->
                val pins = if (showsPins) {
                    places.map { place ->
                        MapPlacePin(
                            id = place.id,
                            coordinate = place.coordinate,
                            symbol = place.symbolKind,
                            name = place.name
                        )
                    }
                } else {
                    emptyList()
                }
                pins
            }.collect(::publishPlacesClaim)
        }
    }

    private fun publishPlacesClaim(pins: List<MapPlacePin>) {
        trailPlacesOverlayState.setClaim(
            TrailPlacesClaim(
                routeKey = routeKey,
                overlay = MapTrailPlacesOverlay(
                    pins = pins,
                    allowLongPressDrop = true
                ),
                handler = placesInteractionHandler
            )
        )
    }

    override fun onCleared() {
        onCancelRename()
        pin.clear()
        trailPlacesOverlayState.clearClaim(routeKey)
        trailPhotosOverlayState.clearClaim(routeKey)
        photoCaptureController.releaseSubject(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey, trailFollow)
        onGpxLimitPromptChoice(confirmed = false)
    }

    suspend fun loadPhotoThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    fun consumePendingOpenPhoto() {
        pendingOpenPhotoIdState.value = null
    }

    fun onTakePhoto() {
        photoCaptureController.requestCamera()
    }

    fun onAddPhotosFromLibrary() {
        photoCaptureController.requestLibrary()
    }

    /**
     * Fetches the Wikimedia Commons photos a community import of this hike still owes it. The
     * preview that downloaded them may be long gone, so the library downloads them again. A try that
     * leaves some of them owed, refused or not downloaded, is said, or the button would seem dead.
     */
    fun onRetryMissingCommunityPhotos() {
        if (!isRetryingCommunityPhotosState.compareAndSet(expect = false, update = true)) return
        clearActionError()
        viewModelScope.launch {
            val copied = hikeRepository.retryCommunityPhotoImport(hikeId).getOrNull()
            isRetryingCommunityPhotosState.value = false
            if (copied?.missingCount != 0) showActionError(HikeDetailError.COMMUNITY_PHOTOS_RETRY_FAILED)
        }
    }

    /**
     * Asks the map shell to start placing a new place for this hike where the map is looking.
     */
    fun onRequestAddPlace() {
        addPlaceRequestRelay.requestAddPlace()
    }

    /** *Share* or *Save to Files*, for the GPX file or the archive with photographs. */
    fun onShareAction(action: HikeShareAction) {
        when (action) {
            is HikeShareAction.Share -> requestShare(action.format)
            is HikeShareAction.SaveToFiles -> when (action.format) {
                HikeExportFormat.GPX -> requestExportGpx()
                HikeExportFormat.PHOTO_ARCHIVE -> requestExportArchive()
            }
        }
    }

    /**
     * Writes the file for Android's share sheet off the main thread. A second request while one
     * is still being written or waiting for the sheet is dropped, so a double tap shares once.
     */
    private fun requestShare(format: HikeExportFormat, allowedMissingPhotoIds: Set<String> = emptySet()) {
        if (!canPrepareExport()) return
        clearActionError()
        exportSuccessState.value = false
        shareState.value = HikeShareState(preparing = format)
        viewModelScope.launch {
            val result = hikeRepository.prepareShareFile(
                hikeId = hikeId,
                format = format,
                allowedMissingPhotoIds = allowedMissingPhotoIds
            )
            val prepared = result.getOrNull()
            if (prepared?.exceedsGpxImportLimits == true) {
                pendingOversizedGpx.value = PendingOversizedGpx.Share(prepared)
                shareState.value = HikeShareState()
                return@launch
            }
            shareState.value = HikeShareState(ready = prepared)
            if (prepared == null) {
                val error = result.exceptionOrNull()
                if (error is HikeArchivePhotosUnavailableException) {
                    archivePhotosPromptState.value = HikeArchivePhotosPrompt(
                        target = HikeArchiveExportTarget.SHARE,
                        availability = error.availability
                    )
                } else {
                    showActionError(
                        when (error) {
                            is HikeExportReadException -> HikeDetailError.EXPORT_UNREADABLE
                            is HikeArchiveTooLargeException -> HikeDetailError.ARCHIVE_TOO_LARGE
                            else -> HikeDetailError.SHARE_FAILED
                        }
                    )
                }
            }
        }
    }

    /**
     * The route has handed the prepared file to the share sheet, or [opened] is false because the
     * sheet couldn't be opened for it.
     */
    fun onShareSheetOpened(opened: Boolean) {
        shareState.value = HikeShareState()
        if (!opened) {
            showActionError(HikeDetailError.SHARE_FAILED)
        }
    }

    private fun canPrepareExport(): Boolean = !isPreparingDocumentState.value &&
        !shareState.value.isBusy &&
        saveRequest.value == null &&
        archivePhotosPromptState.value == null &&
        pendingOversizedGpx.value == null &&
        saveWrite?.isActive != true

    private fun prepareDocument(prepare: suspend (String) -> Unit) {
        if (!canPrepareExport()) return
        clearActionError()
        exportSuccessState.value = false
        isPreparingDocumentState.value = true
        viewModelScope.launch {
            val requestId = UUID.randomUUID().toString()
            try {
                prepare(requestId)
            } finally {
                isPreparingDocumentState.value = false
            }
        }
    }

    private fun requestExportGpx() = prepareDocument { requestId ->
        hikeRepository.prepareGpxSave(hikeId, requestId).onSuccess { prepared ->
            val request = HikeSaveRequest(requestId, HikeExportFormat.GPX, prepared.fileName)
            if (prepared.exceedsImportLimits) {
                pendingOversizedGpx.value = PendingOversizedGpx.Save(request)
            } else {
                saveRequests.prepare(request)
            }
        }.onFailure(::showDocumentSaveFailure)
    }

    private fun requestExportArchive(allowedMissingPhotoIds: Set<String> = emptySet()) = prepareDocument { requestId ->
        hikeRepository.prepareHikeArchiveFileName(hikeId, allowedMissingPhotoIds).onSuccess { plan ->
            archiveSavePlan = ArchiveSavePlan(allowedMissingPhotoIds, plan.photoIds)
            saveRequests.prepare(HikeSaveRequest(requestId, HikeExportFormat.PHOTO_ARCHIVE, plan.fileName))
        }.onFailure(::showDocumentSaveFailure)
    }

    fun onGpxLimitPromptChoice(confirmed: Boolean) {
        val pending = pendingOversizedGpx.getAndUpdate { null } ?: return
        if (confirmed) {
            when (pending) {
                is PendingOversizedGpx.Save -> saveRequests.prepare(pending.request)
                is PendingOversizedGpx.Share -> shareState.value = HikeShareState(ready = pending.file)
            }
        } else {
            applicationScope.launch {
                when (pending) {
                    is PendingOversizedGpx.Save -> hikeRepository.discardPreparedGpxSave(pending.request.id)
                    is PendingOversizedGpx.Share -> hikeRepository.discardPreparedHikeShare(pending.file)
                }
            }
        }
    }

    private sealed interface PendingOversizedGpx {
        val target: HikeGpxLimitPrompt

        data class Save(val request: HikeSaveRequest) : PendingOversizedGpx {
            override val target: HikeGpxLimitPrompt get() = HikeGpxLimitPrompt.SAVE
        }

        data class Share(val file: PreparedShareFile) : PendingOversizedGpx {
            override val target: HikeGpxLimitPrompt get() = HikeGpxLimitPrompt.SHARE
        }
    }

    internal fun claimSaveDocumentLaunch(requestId: String): Boolean = saveRequests.claimLaunch(requestId)

    internal fun onSaveDocumentLaunchFailed(requestId: String) {
        onSaveDocumentResult(requestId, null)
        showActionError(HikeDetailError.EXPORT_FAILED)
    }

    internal fun onSaveDocumentResult(requestId: String, uriString: String?) {
        val request = saveRequests.consumeResult(requestId) ?: return
        val archive = archiveSavePlan
        archiveSavePlan = null
        saveWrite = applicationScope.launch {
            val result = when {
                uriString == null -> {
                    if (request.format == HikeExportFormat.GPX) hikeRepository.discardPreparedGpxSave(requestId)
                    return@launch
                }

                request.format == HikeExportFormat.GPX -> hikeRepository.writePreparedGpxSave(requestId, uriString)

                archive == null -> {
                    hikeRepository.deleteEmptyExportDocument(uriString)
                    Result.failure(HikeExportSnapshotExpiredException())
                }

                else -> hikeRepository.exportHikeArchiveToUri(
                    hikeId = hikeId,
                    uriString = uriString,
                    allowedMissingPhotoIds = archive.allowedMissingPhotoIds,
                    requiredPhotoIds = archive.requiredPhotoIds
                )
            }
            result.onSuccess { exportSuccessState.value = true }.onFailure(::showDocumentSaveFailure)
        }
    }

    private fun showDocumentSaveFailure(error: Throwable) {
        if (error is HikeArchivePhotosUnavailableException) {
            archivePhotosPromptState.value = HikeArchivePhotosPrompt(
                target = HikeArchiveExportTarget.SAVE_TO_FILES,
                availability = error.availability
            )
        } else {
            showActionError(
                when (error) {
                    is HikeExportReadException -> HikeDetailError.EXPORT_UNREADABLE
                    is HikeExportSnapshotExpiredException -> HikeDetailError.EXPORT_EXPIRED
                    is HikeArchiveTooLargeException -> HikeDetailError.ARCHIVE_TOO_LARGE
                    else -> HikeDetailError.EXPORT_FAILED
                }
            )
        }
    }

    // Revalidate the originals the hiker agreed to carry once Files returns, even if a photo row
    // vanished. A fresh process won't have that consent and refuses the ZIP with a retry message.
    private data class ArchiveSavePlan(val allowedMissingPhotoIds: Set<String>, val requiredPhotoIds: Set<String>)

    fun onArchivePromptAction(action: HikeArchivePromptAction) {
        val prompt = archivePhotosPromptState.value ?: return
        archivePhotosPromptState.value = null
        if (action == HikeArchivePromptAction.Dismiss) return
        if (prompt.isPartial) {
            when (prompt.target) {
                HikeArchiveExportTarget.SAVE_TO_FILES ->
                    requestExportArchive(allowedMissingPhotoIds = prompt.availability.missingPhotoIds)
                HikeArchiveExportTarget.SHARE ->
                    requestShare(
                        format = HikeExportFormat.PHOTO_ARCHIVE,
                        allowedMissingPhotoIds = prompt.availability.missingPhotoIds
                    )
            }
        } else {
            when (prompt.target) {
                HikeArchiveExportTarget.SAVE_TO_FILES -> requestExportGpx()
                HikeArchiveExportTarget.SHARE -> requestShare(HikeExportFormat.GPX)
            }
        }
    }

    private data class TrailBreakdownObservation(
        val revision: String,
        val needsBreakdowns: Boolean,
        val route: List<RouteCoordinate>
    )

    private fun observeTrailBreakdowns() {
        viewModelScope.launch {
            preparedHikeFlow
                .map { entry ->
                    entry?.hike?.takeIf { it.route.size > 1 }?.let {
                        TrailBreakdownObservation(
                            revision = entry.data.routeRevision,
                            needsBreakdowns = it.needsTrailBreakdowns,
                            route = it.route
                        )
                    }
                }
                .distinctUntilChanged { old, new ->
                    old?.revision == new?.revision && old?.needsBreakdowns == new?.needsBreakdowns
                }
                .collectLatest { observation ->
                    if (observation == null || !observation.needsBreakdowns || !trailGraphProvider.isAvailable) {
                        return@collectLatest
                    }
                    val breakdowns = withContext(defaultDispatcher) {
                        val ctx = currentCoroutineContext()
                        HikeTrailAnalysis.breakdowns(
                            route = observation.route,
                            provider = trailGraphProvider,
                            checkActive = { ctx.ensureActive() }
                        )
                    }
                    if (!breakdowns.isEmpty) {
                        hikeRepository.saveTrailBreakdowns(
                            hikeId = hikeId,
                            expectedRouteRevision = observation.revision,
                            breakdowns = breakdowns
                        )
                    }
                }
        }
    }

    private data class ElevationFillObservation(
        val lineRevision: String,
        val canFill: Boolean,
        val installedFilesKey: Map<String, List<String>>,
        val route: List<RouteCoordinate>
    )

    private fun sameElevationFillTrigger(old: ElevationFillObservation?, new: ElevationFillObservation?): Boolean {
        val sameRoute = old?.lineRevision == new?.lineRevision && old?.canFill == new?.canFill
        return sameRoute && (new?.canFill != true || old?.installedFilesKey == new.installedFilesKey)
    }

    private fun observeElevationFill() {
        viewModelScope.launch {
            combine(
                preparedHikeFlow,
                offlineCountryRepository.state
                    .map { state ->
                        state.installed.entries.associate { (id, record) ->
                            id to record.files.map { file -> file.fileName }
                        }
                    }
                    .distinctUntilChanged()
            ) { entry, installedFiles ->
                entry?.hike?.let {
                    ElevationFillObservation(
                        lineRevision = entry.data.elevationRevision,
                        canFill = HikeElevationFill.canFill(it),
                        installedFilesKey = installedFiles,
                        route = it.route
                    )
                }
            }
                .distinctUntilChanged(::sameElevationFillTrigger)
                .flowOn(defaultDispatcher)
                .collectLatest { observation ->
                    val token = ++activeElevationRequestToken
                    if (observation == null || !observation.canFill || !routeElevationSource.isAvailable) {
                        isReadingElevationState.value = false
                        return@collectLatest
                    }
                    isReadingElevationState.value = true
                    try {
                        val samples = withContext(defaultDispatcher) {
                            routeElevationSource.samplesOf(observation.route)
                        }
                        if (samples != null) {
                            hikeRepository.fillHikeElevation(hikeId = hikeId, samples = samples)
                        }
                    } finally {
                        if (activeElevationRequestToken == token) {
                            isReadingElevationState.value = false
                        }
                    }
                }
        }
    }

    /**
     * Asks Wikimedia Commons for photos along this hike once per opening if it has none and the
     * hiker's switch is on — see [HikeCommonsPhotoQuestion].
     */
    private fun observeCommonsPhotos() {
        viewModelScope.launch {
            combine(
                preparedHikeFlow
                    .map { entry ->
                        entry?.hike?.let {
                            HikeCommonsLine(
                                revision = entry.data.routeRevision,
                                route = it.route,
                                isOwed = HikeCommonsPhotos.isOwed(it)
                            )
                        }
                    }
                    .flowOn(defaultDispatcher),
                userSettingsRepository.userSettings
                    .catch { exception ->
                        // Unreadable settings never send the line to Wikimedia.
                        if (exception is IOException) {
                            emit(
                                UserSettings(commonsPhotosEnabled = false)
                            )
                        } else {
                            throw exception
                        }
                    }
                    .map { it.commonsPhotosEnabled }
            ) { line, isEnabled ->
                line?.let {
                    HikeCommonsPhotoQuestion.Request(
                        lineRevision = it.revision,
                        route = it.route,
                        isOwed = it.isOwed,
                        isEnabled = isEnabled
                    )
                }
            }
                .distinctUntilChanged { old, new -> old != null && new != null && old.isSameAs(new) }
                .collect { request -> if (request != null) commonsPhotoQuestion.onRequest(request) }
        }
    }

    private fun observePhotoPins() {
        viewModelScope.launch {
            combine(
                hikeFlow
                    .map { hike -> hike?.let { it.photos to it.tintHex } }
                    .distinctUntilChanged(),
                clockPreferenceState,
                ::Pair
            ).collect { (source, is24Hour) ->
                trailPhotosOverlayState.setHikePhotos(
                    routeKey = routeKey,
                    photos = source?.first.orEmpty(),
                    tintHex = source?.second.orEmpty(),
                    words = photoPinWords,
                    is24Hour = is24Hour,
                    handler = photosInteractionHandler
                )
            }
        }
    }

    private fun resolvePhotoAnchorCoordinate(): GeoCoordinate? {
        val profile = latestProfile
        val progress = trailWalkController.progressState.value
        val liveAnchor = if (progress.hikeId == hikeId && progress.isOnRoute) {
            progress.lastMatchedDistanceMeters?.let { dist ->
                profile?.coordinateAt(dist)?.let { coord -> LiveTrailAnchor(dist, coord) }
            }
        } else {
            null
        }
        return PhotoTrailAnchor.coordinate(
            profile = profile,
            live = liveAnchor,
            scrubbedMeters = scrubDistanceState.value.takeIf { it > 0.0 }
        )
    }

    fun onSetShowPlacePins(enabled: Boolean) {
        pinSaves.save(HikeControl.PLACE_PINS, enabled, ::savePlacePins)
    }

    /**
     * Try Again saves each switch whose change failed with the value the hiker asked for; Dismiss
     * hides the banner alone, as each switch already shows what is stored.
     */
    fun onControlSaveAction(action: HikeControlSaveAction) {
        for ((control, token) in action.failedRequests) {
            val saves = when (control) {
                HikeControl.PLACE_PINS -> pinSaves
                HikeControl.FOLLOW_TRAIL -> {
                    val follow = followControl.value
                    val generation = action.generation
                    if (generation != follow.generation || generation != hikeRepository.hikeGeneration(hikeId)) continue
                    follow.saves
                }
            }
            when (action.button) {
                HikeControlSaveButton.RETRY -> saves.retryFailure(control, token)
                HikeControlSaveButton.DISMISS -> saves.dismissFailure(control, token)
            }
        }
    }

    fun consumePendingOpenPlace() {
        pendingOpenPlaceIdState.value = null
    }

    fun consumePendingAddPlaceCoordinate() {
        pendingAddPlaceCoordinateState.value = null
    }

    fun walkActiveSeconds(): Double = trailWalkController.activeSeconds()

    fun onWalkAction(
        action: HikeWalkAction,
        onOpenWalkShare: (HikeId, String) -> Unit = { _, _ -> },
        onOpenWalkSummary: (HikeId, String) -> Unit
    ) {
        when (action) {
            is HikeWalkAction.ToggleWalk -> handleToggleWalk(action)
            is HikeWalkAction.PermissionResult -> handlePermissionResult(action.grantedFine, action.grantedCoarse)
            HikeWalkAction.RequestEndWalk -> {
                askedEndWalkKey = trailWalkController.sessionState.value.activeWalkKey?.takeIf { it.hikeId == hikeId }
                showEndWalkDialogState.value = true
            }
            HikeWalkAction.CancelEndWalk -> {
                askedEndWalkKey = null
                showEndWalkDialogState.value = false
            }
            HikeWalkAction.ConfirmEndWalk -> handleConfirmEndWalk()
            HikeWalkAction.DismissEndRefused -> showEndWalkRefusedDialogState.value = false
            HikeWalkAction.DismissStartRefused -> showStartWalkRefusedDialogState.value = false
            is HikeWalkAction.SetAutoFollow -> {
                val control = followControl.value
                if (action.generation != control.generation) return
                if (action.generation != hikeRepository.hikeGeneration(hikeId)) return
                control.saves.save(HikeControl.FOLLOW_TRAIL, action.enabled) { enabled ->
                    saveAutoFollow(enabled, action.generation)
                }
            }
            is HikeWalkAction.SelectTab -> selectedTabState.value = action.tab
            HikeWalkAction.RetryJunctionSpeech -> trailWalkController.retryJunctionSpeech()
            is HikeWalkAction.OpenWalkSummary -> onOpenWalkSummary(hikeId, action.walkId)
            is HikeWalkAction.OpenWalkShare -> onOpenWalkShare(hikeId, action.walkId)
        }
    }

    private fun handleToggleWalk(action: HikeWalkAction.ToggleWalk) {
        val state = uiState.value
        if (state.isRecordingActive || state.isWalkingOtherHike || state.walkToggle != action) return
        val missingWalk = action.phase != null && action.walk == null
        if (missingWalk || action.generation != hikeRepository.hikeGeneration(hikeId)) return
        if (action.phase == TrailWalkPhase.FOLLOWING) {
            action.walk?.let { walk -> viewModelScope.launch { trailWalkController.pause(walk) } }
        } else if (launchConfigHolder.current.value.enableSimulatedLocation) {
            executeWalkPermissionAction(action)
        } else {
            pendingWalk = action
            locationRequests.ask(action.walk?.startedAtEpochMillis?.toString() ?: "START")
        }
    }

    private fun takeAnsweredWalk(): HikeWalkAction.ToggleWalk? {
        val pending = pendingWalk
        pendingWalk = null
        val answered = locationRequests.takeAnswered() ?: return null
        return pending ?: answered.toLongOrNull()?.let { startedAt ->
            val walk = AskedWalkKey(hikeId, startedAt)
            HikeWalkAction.ToggleWalk(hikeRepository.hikeGeneration(hikeId), TrailWalkPhase.PAUSED, walk)
        }
    }

    private fun handlePermissionResult(grantedFine: Boolean, grantedCoarse: Boolean) {
        val action = takeAnsweredWalk() ?: return
        if (action.generation != hikeRepository.hikeGeneration(hikeId)) return
        if (grantedFine) {
            executeWalkPermissionAction(action)
        } else {
            // The banner says the latest failure, so an older one makes room for this refusal.
            actionErrorState.update { ActionErrorState(failureCount = it.failureCount + 1) }
            trailWalkController.onLocationPermissionDenied(hasCoarse = grantedCoarse)
        }
    }

    private fun executeWalkPermissionAction(action: HikeWalkAction.ToggleWalk) {
        viewModelScope.launch {
            // An answer that outlived the process can be here before the walk it is about.
            trailWalkController.restoreAtLaunch()
            if (action.generation != hikeRepository.hikeGeneration(hikeId)) return@launch
            if (action.walk != null) {
                trailWalkController.resume(action.walk)
                return@launch
            }
            // A permission refusal is already shown from the session's permission issue, a
            // recording asked for at the same moment comes first and shows itself, and a repeated
            // tap that queued behind a start that went through finds this hike walking.
            val started = trailWalkController.startByHand(hikeId, action.generation)
            val session = trailWalkController.sessionState.value
            val isWalkingThisHike = session.isWalkActive && session.walkedHikeId == hikeId
            val gaveWay = recordingController.isStartPending || recordingController.state.value.isActive
            val isExplained = session.permissionIssue != null || gaveWay || isWalkingThisHike
            if (!started && !isExplained) {
                showStartWalkRefusedDialogState.value = true
            }
        }
    }

    internal val savedWalks = HikeNavigationResults<String>()

    private fun handleConfirmEndWalk() {
        val expectedWalk = askedEndWalkKey
            ?: trailWalkController.sessionState.value.activeWalkKey?.takeIf { it.hikeId == hikeId }
        askedEndWalkKey = null
        showEndWalkDialogState.value = false
        if (expectedWalk == null) return
        viewModelScope.launch {
            when (val end = trailWalkController.endWalk(expectedWalk)) {
                is TrailWalkEnd.Kept -> {
                    trailWalkController.consumeLastEndedWalk(end.walk.id)
                    savedWalks.publish(end.walk.id)
                    // *End and Save Hike* once the walk covered its trail is a finish.
                    appReviewPrompt.walkWasEndedAndSaved(end.walk)
                }
                // It finished its trail while the question was up, and the hiker asked for its end.
                TrailWalkEnd.Stale ->
                    hikeRepository.observeWalks(hikeId).first()
                        .firstOrNull { it.startedAtEpochMillis == expectedWalk.startedAtEpochMillis }
                        ?.let { savedWalks.publish(it.id) }
                TrailWalkEnd.Discarded -> Unit
                TrailWalkEnd.Refused -> showEndWalkRefusedDialogState.value = true
            }
        }
    }

    /**
     * The walk engine stores Follow and applies it once stored, one change at a time for every
     * screen, so a screen closed while saving can never leave the walk on another value than the store.
     */
    private suspend fun saveAutoFollow(enabled: Boolean, generation: Long?): ControlSaveOutcome = when {
        generation != hikeRepository.hikeGeneration(hikeId) -> ControlSaveOutcome.ABANDONED
        trailWalkController.setAutoFollowEnabled(hikeId, enabled, generation) -> ControlSaveOutcome.SAVED
        generation != hikeRepository.hikeGeneration(hikeId) || isHikeGone() -> ControlSaveOutcome.ABANDONED
        else -> ControlSaveOutcome.FAILED
    }

    /**
     * Follow takes a fresh reading after each save so an older value still on its way cannot undo
     * the new choice. Place Pins shows the requested value until the settings store agrees.
     */
    private fun observeStoredControlValues() {
        viewModelScope.launch {
            followControl.collectLatest { control ->
                val follow = observeSnapshots(control)
                    .retryWhen { cause, _ ->
                        // Keep the last snapshot while storage recovers. Only a successful null read means deletion.
                        when (cause) {
                            is IOException,
                            is SQLiteDatabaseLockedException,
                            is SQLiteTableLockedException,
                            is SQLiteDiskIOException -> delay(HIKE_READ_RETRY_MILLIS)
                            else -> return@retryWhen false
                        }
                        true
                    }
                    .onEach(snapshots::emit)
                    .mapNotNull { it?.hike?.autoFollowEnabled }
                    .distinctUntilChanged()
                control.saves.observeStored(HikeControl.FOLLOW_TRAIL, follow)
            }
        }
        viewModelScope.launch {
            userSettingsRepository.userSettings
                .map { it.showsPlacePins }
                .distinctUntilChanged()
                .catch { exception -> if (exception !is IOException) throw exception }
                .collect { pinSaves.onStored(HikeControl.PLACE_PINS, it) }
        }
    }

    private suspend fun isHikeGone(): Boolean = try {
        hikeRepository.observeHike(hikeId).first() == null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun savePlacePins(enabled: Boolean): ControlSaveOutcome = try {
        userSettingsRepository.setShowsPlacePins(enabled)
        ControlSaveOutcome.SAVED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ControlSaveOutcome.FAILED
    }

    /**
     * Moves the graph's tracker to [distanceMeters], and the map's pin under it. While a screen is
     * pushed over this one the pin moves only if it is still the one this screen placed: the screen
     * above may have placed its own (a walk's summary, a photo shown on the map), and a screen
     * that placed none (Record, Edit Route, a place) keeps the follow marker's pin moving.
     */
    fun onScrubDistance(distanceMeters: Double) {
        val profile = latestProfile ?: return
        scrubDistanceState.value = distanceMeters.coerceIn(0.0, profile.totalDistanceMeters)
        followPinRevision = null
        showsPin = true
        val ownsMap = mapClaimCoordinator.activeClaim.value?.trailFollow === trailFollow
        val highlight = pinUnderTracker() ?: return
        if (ownsMap) pin.move(highlight) else pin.follow(highlight)
    }

    /**
     * Puts the pin back under the tracker each time this screen owns the map again: a screen that
     * was pushed over it (a walk's summary, a photo) may have placed its own pin or taken it off.
     */
    private fun observeMapOwnership() {
        viewModelScope.launch {
            mapClaimCoordinator.activeClaim
                .map { it?.trailFollow === trailFollow }
                .distinctUntilChanged()
                .collect { ownsMap -> if (ownsMap) placePin() }
        }
    }

    private fun followMarker(revision: String?, distance: Double?) {
        if (revision != null && revision == latestData?.routeRevision && distance != null) {
            onScrubDistance(distance)
            followPinRevision = revision
        } else if (followPinRevision != null) {
            clearFollowPin()
        }
    }

    private fun clearFollowPin() {
        followPinRevision = null
        showsPin = false
        scrubDistanceState.value = 0.0
        pin.clear()
    }

    private fun placePin() {
        pinUnderTracker()?.let(pin::move)
    }

    private fun pinUnderTracker(): MapRouteHighlight? {
        val profile = latestProfile?.takeIf { showsPin } ?: return null
        val distance = scrubDistanceState.value.coerceIn(0.0, profile.totalDistanceMeters)
        return profile.coordinateAt(distance)?.let { coordinate ->
            MapRouteHighlight(
                hikeId = hikeId,
                coordinate = coordinate,
                tintHex = latestTintHex.ifBlank { RouteTint.DEFAULT_HEX }
            )
        }
    }

    /** The route's report of the reader's 12/24-hour clock, so the photo pins announce times on it. */
    fun onClockPreferenceChanged(is24Hour: Boolean) {
        clockPreferenceState.value = is24Hour
    }

    fun onZoomToRoute() {
        val bounds = latestProfile?.boundingBox ?: return
        dispatchFitBounds(bounds)
    }

    fun onStartRename() {
        if (renameGuard == null) renameGuard = driveChanges.beginRename(hikeId)
        val currentTitle = uiState.value.hike?.displayTitle.orEmpty()
        titleDraftState.value = currentTitle
        isRenamingState.value = true
        clearActionError()
    }

    fun onTitleDraftChange(draft: String) {
        titleDraftState.value = draft
    }

    fun onCancelRename() {
        isRenamingState.value = false
        renameGuard?.close()
        renameGuard = null
    }

    fun onCommitRename() {
        if (!isRenamingState.value) return
        val draft = titleDraftState.value
        viewModelScope.launch {
            val result = hikeRepository.renameHike(hikeId, draft)
            if (result.isSuccess) {
                onCancelRename()
                clearActionError()
            } else {
                showActionError(HikeDetailError.RENAME_FAILED)
            }
        }
    }

    fun onRequestDelete() {
        showDeleteDialogState.value = true
    }

    fun onCancelDelete() {
        showDeleteDialogState.value = false
    }

    internal val deletedHikes = HikeNavigationResults<HikeId>()

    fun onConfirmDelete() {
        showDeleteDialogState.value = false
        viewModelScope.launch {
            // Also when this screen closes meanwhile: the walk along a hike that is gone ends with it.
            val result = withContext(NonCancellable) {
                hikeRepository.deleteHike(hikeId).onSuccess { trailWalkController.onHikeDeleted(hikeId) }
            }
            if (result.isSuccess) {
                routeHighlightState.clearIfHike(hikeId)
                clearActionError()
                deletedHikes.publish(hikeId)
            } else {
                showActionError(HikeDetailError.DELETE_FAILED)
            }
        }
    }

    private fun showActionError(error: HikeDetailError) {
        actionErrorState.update { ActionErrorState(error, failureCount = it.failureCount + 1) }
    }

    private fun clearActionError() {
        actionErrorState.update { it.copy(error = null) }
    }

    fun onDismissMessages() {
        clearActionError()
        exportSuccessState.value = false
        trailWalkController.dismissPermissionIssue()
    }

    fun onOfflineAction(action: HikeOfflineAction) {
        when (action) {
            HikeOfflineAction.OpenDialog -> showOfflineDialogState.value = true
            HikeOfflineAction.DismissDialog -> showOfflineDialogState.value = false
            is HikeOfflineAction.Download -> viewModelScope.launch {
                offlineCountryRepository.downloadCountry(action.countryId)
            }

            is HikeOfflineAction.Retry -> viewModelScope.launch {
                offlineCountryRepository.retryDownload(action.countryId)
            }

            is HikeOfflineAction.Cancel -> viewModelScope.launch {
                offlineCountryRepository.cancelDownload(action.countryId)
            }

            HikeOfflineAction.DeleteKeptTiles -> viewModelScope.launch {
                if (keptTileStore.releaseHike(hikeId).isFailure) {
                    showActionError(HikeDetailError.KEPT_TILES_DELETE_FAILED)
                }
            }
        }
    }

    private fun dispatchFitBounds(bounds: GeoBoundingBox) {
        mapClaimCoordinator.requestCameraCommand(routeKey = routeKey, command = fitBounds(bounds))
    }

    private fun fitBounds(bounds: GeoBoundingBox) =
        MapCameraCommand.FitBounds(id = mapClaimCoordinator.nextCommandId(), bounds = bounds)

    private class DetailSnapshot(val hike: Hike, val generation: Long?)

    private class PreparedHike(val snapshot: DetailSnapshot, val data: PreparedDetailData) {
        val hike: Hike get() = snapshot.hike
    }

    private data class PreparedDetailData(
        val profile: RouteProfile,
        val shape: RouteShape?,
        val statistics: HikeRouteStatistics,
        val segments: List<RouteSegment>,
        val routeRevision: String,
        val elevationRevision: String
    )

    private data class ExportAndElevationTransient(
        val archivePhotosPrompt: HikeArchivePhotosPrompt?,
        val gpxLimitPrompt: HikeGpxLimitPrompt?,
        val exportSuccess: Boolean,
        val isPreparingDocument: Boolean,
        val share: HikeShareState,
        val isReadingElevation: Boolean,
        val isSearchingCommonsPhotos: Boolean
    )

    private class HikeCommonsLine(val revision: String, val route: List<RouteCoordinate>, val isOwed: Boolean)

    private data class ActionErrorState(val error: HikeDetailError? = null, val failureCount: Int = 0)

    private data class TransientDetailState(
        val isRenaming: Boolean,
        val showDeleteDialog: Boolean,
        val actionError: HikeDetailError?,
        val failureCount: Int,
        val failedControlSaves: Map<HikeControl, Long>,
        val shownControlValues: Map<HikeControl, Boolean>,
        val archivePhotosPrompt: HikeArchivePhotosPrompt?,
        val gpxLimitPrompt: HikeGpxLimitPrompt?,
        val exportSuccess: Boolean,
        val isPreparingDocument: Boolean,
        val share: HikeShareState,
        val isReadingElevation: Boolean,
        val isSearchingCommonsPhotos: Boolean
    )

    private data class PhotosSectionBundle(
        val orderedPhotos: List<HikePhoto> = emptyList(),
        val anchoredCount: Int = 0,
        val canMatchPhotos: Boolean = false,
        val missingCommunityPhotoCount: Int = 0,
        val isRetryingCommunityPhotos: Boolean = false
    )

    private data class WalkSectionState(
        val selectedTab: HikeDetailTab,
        val walks: List<HikeWalk>,
        val session: TrailWalkSessionState,
        val isRecordingActive: Boolean,
        val dialogs: WalkDialogs
    )

    private data class WalkDialogs(
        val showEndWalkDialog: Boolean,
        val showEndWalkRefusedDialog: Boolean,
        val showStartWalkRefusedDialog: Boolean
    )

    private data class PlacesSectionBundle(
        val rows: List<TrailPlaceRow>,
        val pendingOpenPlaceId: String?,
        val pendingAddPlaceCoordinate: GeoCoordinate?,
        val photosSummary: PhotosSectionBundle = PhotosSectionBundle(),
        val pendingOpenPhotoId: String? = null
    )

    private data class OfflineAndWalkBundle(
        val coverage: OfflineRouteCoverage,
        val repoState: OfflineCountriesState,
        val showOfflineDialog: Boolean,
        val walkState: WalkSectionState,
        val placesBundle: PlacesSectionBundle
    )

    private companion object {
        const val HIKE_READ_RETRY_MILLIS = 5_000L
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_CLAIM_DEPTH = 1
    }
}

private fun buildOfflineCoverageState(
    coverage: OfflineRouteCoverage,
    repoState: OfflineCountriesState,
    settings: UserSettings,
    showDialog: Boolean
): HikeOfflineCoverageState {
    val isOpenHikes = MapStyleCatalog.style(settings.mapStyleId).supportsOfflineCountries
    val drawnIds = repoState.installed.keys.filter { repoState.isDrawn(it) }.toSet()
    val saving = OfflineRouteCoverageCalculator.evaluateSaving(coverage, drawnIds)
    val crossedIds = coverage.crossed.map { it.id }
    val activeDownload = crossedIds.firstNotNullOfOrNull { repoState.downloads[it] }
    val missing = coverage.crossed.mapNotNull { crossed ->
        if (crossed.id in drawnIds || crossed.id in repoState.downloads) {
            null
        } else {
            repoState.offered.firstOrNull { it.id == crossed.id } ?: crossed
        }
    }
    val missingByteCounts = missing.associate { country -> country.id to repoState.byteCount(country) }
    return HikeOfflineCoverageState(
        isOpenHikesMap = isOpenHikes,
        crossed = coverage.crossed,
        missing = missing,
        missingByteCounts = missingByteCounts,
        activeDownload = activeDownload,
        saving = saving,
        includesDetail = repoState.includesDetail,
        includesElevation = repoState.includesElevation,
        showDialog = showDialog
    )
}
