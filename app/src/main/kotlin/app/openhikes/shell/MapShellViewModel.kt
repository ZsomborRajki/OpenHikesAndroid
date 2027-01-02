package app.openhikes.shell

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.CameraCaptureTempStore
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.DarkModeAtLaunch
import app.openhikes.core.data.DriveLibraryChanges
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.data.MapViewpointRepository
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.PhotoMetadataCodec
import app.openhikes.core.data.PhotoStagingManager
import app.openhikes.core.data.StagedPlacePhotoStore
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.OffTrailQuestion
import app.openhikes.core.location.QuickSettingsRecordingCoordinator
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.location.activityHaptics
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityMapInteractionHandler
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapLibraryLineOverlay
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapPlaceMarker
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapRouteOverlay
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.MapTrailDraftOverlay
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.MapVisibleRegion
import app.openhikes.core.map.MapWalkCoverageOverlay
import app.openhikes.core.map.MapWalkTimeLeft
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureRequest
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.RouteShading
import app.openhikes.core.map.RouteShadingState
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.map.toMapLibraryLineOverlay
import app.openhikes.core.map.toMapRouteOverlay
import app.openhikes.core.map.toSelectedRouteOverlay
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.CreationTipsAudience
import app.openhikes.core.model.EndWalkForRecordingPromptState
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.HikeTrailAnalysis
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryLineHitTest
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.model.MapActivityCapsuleControls
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapBasemapDecision
import app.openhikes.core.model.MapBasemapNotice
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.MapScaleReading
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RecordingStartHandoff
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopPromptState
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteShadeStretch
import app.openhikes.core.model.RouteSteepness
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkEndPromptState
import app.openhikes.core.model.WalkTimeLeft
import app.openhikes.core.model.WalkTimeLeftMark
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.hapticsOnChange
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.CommonsPhotoDetailRoute
import app.openhikes.core.ui.navigation.CommonsPhotoGroupRoute
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.LibraryTotalsRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.widget.TrailWidgetSnapshotCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coarse UI state for map overlays and attribution chrome, deliberately excluding high-frequency
 * camera/scroll ticks so root shell composables do not recompose during pan/zoom gestures.
 */
@Immutable
data class MapChromeUiState(
    val overlayState: MapOverlayState = MapOverlayState(),
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val showAttributionDialog: Boolean = false
)

/**
 * Root ViewModel coordinating map chrome, route overlays, search query, trail-following chrome,
 * and route-owned map claims.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MapShellViewModel internal constructor(
    private val userSettingsRepository: UserSettingsRepository,
    private val hikeRepository: HikeRepository,
    private val offlineCountryRepository: OfflineCountryRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    routeHighlightState: RouteHighlightState,
    walkOverlayState: WalkOverlayState,
    private val routeEditOverlayState: RouteEditOverlayState,
    private val trailDraftOverlayState: TrailDraftOverlayState,
    private val mapCameraTracker: MapCameraTracker,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    private val communityOverlayState: CommunityOverlayState,
    private val photoCaptureController: PhotoCaptureController,
    private val addPlaceRequestRelay: AddPlaceRequestRelay,
    private val trailGraphProvider: TrailGraphProvider,
    private val weatherRepository: WeatherRepository,
    private val locationFeed: LocationFeed,
    hikerPositionFeed: HikerPositionFeed,
    private val clock: OpenHikesClock,
    private val launchConfigHolder: LaunchConfigHolder,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    appReviewPrompt: AppReviewPrompt,
    private val trailWidgetSnapshotCoordinator: TrailWidgetSnapshotCoordinator? = null,
    mapViewpointRepository: MapViewpointRepository? = null,
    private val communitySessionStore: CommunitySessionStore? = null,
    private val basemapCoordinator: MapBasemapCoordinator? = null,
    private val libraryStorage: LibraryStorage = LibraryStorage { LibraryStorageState.DURABLE },
    private val stagedPlacePhotoStore: StagedPlacePhotoStore? = null,
    private val communityStagingManager: CommunityStagingManager? = null,
    private val photoStagingManager: PhotoStagingManager? = null,
    private val libraryBackupRepository: LibraryBackupRepository? = null,
    internal val mapFocusGate: MapFocusGate = MapFocusGate(),
    private val routeShadingState: RouteShadingState = RouteShadingState(),
    recordingEntryCoordinator: RecordingEntryCoordinator = RecordingEntryCoordinator(),
    mapStyleIdUntilRead: String = MapStyleCatalog.default.id,
    applicationScope: CoroutineScope? = null,
    internal val driveChanges: DriveLibraryChanges = DriveLibraryChanges()
) : ViewModel() {
    @Inject
    constructor(
        userSettingsRepository: UserSettingsRepository,
        hikeRepository: HikeRepository,
        offlineCountryRepository: OfflineCountryRepository,
        firstRunTipsRepository: FirstRunTipsRepository,
        mapClaimCoordinator: MapClaimCoordinator,
        recordingController: RecordingController,
        trailWalkController: TrailWalkController,
        routeHighlightState: RouteHighlightState,
        walkOverlayState: WalkOverlayState,
        routeEditOverlayState: RouteEditOverlayState,
        trailDraftOverlayState: TrailDraftOverlayState,
        mapCameraTracker: MapCameraTracker,
        trailPlacesOverlayState: TrailPlacesOverlayState,
        trailPhotosOverlayState: TrailPhotosOverlayState,
        communityOverlayState: CommunityOverlayState,
        photoCaptureController: PhotoCaptureController,
        addPlaceRequestRelay: AddPlaceRequestRelay,
        trailGraphProvider: TrailGraphProvider,
        weatherRepository: WeatherRepository,
        locationFeed: LocationFeed,
        hikerPositionFeed: HikerPositionFeed,
        clock: OpenHikesClock,
        launchConfigHolder: LaunchConfigHolder,
        trailWidgetSnapshotCoordinator: TrailWidgetSnapshotCoordinator,
        mapViewpointRepository: MapViewpointRepository,
        communitySessionStore: CommunitySessionStore,
        basemapCoordinator: MapBasemapCoordinator,
        libraryStorage: LibraryStorage,
        libraryBackupRepository: LibraryBackupRepository,
        appReviewPrompt: AppReviewPrompt,
        stagedPlacePhotoStore: StagedPlacePhotoStore,
        communityStagingManager: CommunityStagingManager,
        photoStagingManager: PhotoStagingManager,
        mapFocusGate: MapFocusGate,
        routeShadingState: RouteShadingState,
        recordingEntryCoordinator: RecordingEntryCoordinator,
        darkModeAtLaunch: DarkModeAtLaunch,
        @ApplicationScope applicationScope: CoroutineScope,
        driveChanges: DriveLibraryChanges,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
    ) : this(
        userSettingsRepository = userSettingsRepository,
        hikeRepository = hikeRepository,
        offlineCountryRepository = offlineCountryRepository,
        firstRunTipsRepository = firstRunTipsRepository,
        mapClaimCoordinator = mapClaimCoordinator,
        recordingController = recordingController,
        trailWalkController = trailWalkController,
        routeHighlightState = routeHighlightState,
        walkOverlayState = walkOverlayState,
        routeEditOverlayState = routeEditOverlayState,
        trailDraftOverlayState = trailDraftOverlayState,
        mapCameraTracker = mapCameraTracker,
        trailPlacesOverlayState = trailPlacesOverlayState,
        trailPhotosOverlayState = trailPhotosOverlayState,
        communityOverlayState = communityOverlayState,
        photoCaptureController = photoCaptureController,
        addPlaceRequestRelay = addPlaceRequestRelay,
        trailGraphProvider = trailGraphProvider,
        weatherRepository = weatherRepository,
        locationFeed = locationFeed,
        hikerPositionFeed = hikerPositionFeed,
        clock = clock,
        launchConfigHolder = launchConfigHolder,
        defaultDispatcher = defaultDispatcher,
        appReviewPrompt = appReviewPrompt,
        trailWidgetSnapshotCoordinator = trailWidgetSnapshotCoordinator as TrailWidgetSnapshotCoordinator?,
        mapViewpointRepository = mapViewpointRepository as MapViewpointRepository?,
        communitySessionStore = communitySessionStore as CommunitySessionStore?,
        basemapCoordinator = basemapCoordinator as MapBasemapCoordinator?,
        libraryStorage = libraryStorage,
        libraryBackupRepository = libraryBackupRepository,
        stagedPlacePhotoStore = stagedPlacePhotoStore as StagedPlacePhotoStore?,
        communityStagingManager = communityStagingManager as CommunityStagingManager?,
        photoStagingManager = photoStagingManager as PhotoStagingManager?,
        mapFocusGate = mapFocusGate,
        routeShadingState = routeShadingState,
        recordingEntryCoordinator = recordingEntryCoordinator,
        mapStyleIdUntilRead = darkModeAtLaunch.defaultMapStyleId,
        applicationScope = applicationScope,
        driveChanges = driveChanges
    )
    private val showAttributionDialog = MutableStateFlow(false)
    private val temporaryLibraryNotice = MutableStateFlow(false)
    private val fullPhoneNotice = MutableStateFlow<Boolean?>(null)
    private val recoverableLibrary = MutableStateFlow(false)
    private var cameraReadBusyToken: Long? = null
    private val searchQueryState = MutableStateFlow("")
    private val openHikeFromMapRequestState = MutableStateFlow<Pair<Int, HikeId>?>(null)
    private val junctionWarnings = MapJunctionWarnings(
        controller = trailWalkController,
        scope = viewModelScope,
        applicationScope = applicationScope ?: viewModelScope
    )
    private val activityCapsuleCoordinator = MapActivityCapsuleCoordinator(
        recordingController = recordingController,
        trailWalkController = trailWalkController,
        scope = viewModelScope,
        appReviewPrompt = appReviewPrompt
    )

    /**
     * Brings back what the last launch left open: a recording or a kept hike first, since a walk
     * restored while the recorder looks would find it taken, then the walk. Done once for this
     * launch, after its housekeeping or as soon as a tap on Record needs the answer.
     */
    private val launchLook = viewModelScope.launch(start = CoroutineStart.LAZY) {
        if (!launchConfigHolder.current.value.disableAutomaticRecovery) {
            recordingController.recoverOpenSession()
        }
        trailWalkController.restoreAtLaunch()
    }
    private val recordingStart = MapRecordingStart(
        recordingController = recordingController,
        entryCoordinator = recordingEntryCoordinator,
        locationFeed = locationFeed,
        launchConfigHolder = launchConfigHolder,
        scope = viewModelScope
    )
    private val walkSwitchCoordinator = WalkSwitchRecordingCoordinator(
        recordingController = recordingController,
        trailWalkController = trailWalkController,
        launchLook = launchLook,
        recordingStart = recordingStart,
        scope = viewModelScope
    )
    private val myLocationCoordinator = MyLocationCoordinator(
        hikerPositionFeed = hikerPositionFeed,
        locationFeed = locationFeed,
        pendingCameraCommand = mapClaimCoordinator.pendingCameraCommand,
        scope = viewModelScope,
        onHikerAsked = { coordinate -> focusWeatherOnHiker(coordinate) }
    )
    private val usesHikerPosition = launchConfigHolder.current.value.let {
        !it.isUiTesting || it.enableSimulatedLocation
    }

    // Only a fix that still says where the hiker is now may decide where the map opens: an hours-old
    // cache would open it on the last trailhead instead.
    private val freshHikerCoordinate = viewModelScope.async(start = CoroutineStart.UNDISPATCHED) {
        if (usesHikerPosition) locationFeed.freshLastKnownCoordinate() else null
    }
    private val launchCamera = MapLaunchCameraCoordinator(
        launchConfig = launchConfigHolder.current.value,
        knownHikerCoordinate = freshHikerCoordinate::await,
        mapViewpointRepository = mapViewpointRepository,
        mapClaimCoordinator = mapClaimCoordinator,
        isFollowingHiker = { myLocationCoordinator.isFollowing },
        scope = viewModelScope
    )
    private val cameraStateFlow = MutableStateFlow(launchCamera.initialCamera.value ?: MapCameraState())

    @Volatile
    private var hasCameraMoved = false

    /**
     * The selected hike's full route as last read. All of it is kept, not only its middle, because
     * the map starts from it again when it comes back from the background.
     */
    @Volatile
    private var latestSelectedRoute: HikeMapRoute? = null

    /** The thinned line of every hike, the selected and the hidden one included. */
    @Volatile
    private var latestLibraryLines: List<LibraryLine> = emptyList()

    @Volatile
    private var latestVisibleLibraryLines: List<LibraryLine> = emptyList()

    @Volatile
    private var latestSelectedRouteLines: List<LibraryLine> = emptyList()

    /** Where the map opens, or `null` while that is still being read from disk. */
    val initialCameraState: StateFlow<MapCameraState?> = launchCamera.initialCamera
    val isMapRotated: StateFlow<Boolean> = cameraStateFlow
        .map { it.isRotatedOrTilted }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = cameraStateFlow.value.isRotatedOrTilted
        )

    /** Changes on every camera frame; only the compass needle may collect it. */
    val mapBearing: StateFlow<Double> = cameraStateFlow
        .map { it.bearing }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = cameraStateFlow.value.bearing
        )

    /** Changes on every camera frame; only the scale bar leaf may collect it. */
    val mapScale: StateFlow<MapScaleReading> = cameraStateFlow
        .map { MapScaleBarPolicy.reading(latitude = it.center.latitude, zoom = it.zoom) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = MapScaleBarPolicy.reading(
                latitude = cameraStateFlow.value.center.latitude,
                zoom = cameraStateFlow.value.zoom
            )
        )
    val searchQuery: StateFlow<String> = searchQueryState.asStateFlow()
    val openHikeFromMapRequest: StateFlow<Pair<Int, HikeId>?> = openHikeFromMapRequestState.asStateFlow()
    val pendingCameraCommand: StateFlow<MapCameraCommand?> = mapClaimCoordinator.pendingCameraCommand
    val routeHighlight: StateFlow<MapRouteHighlight?> = routeHighlightState.highlight
    val walkCoverageOverlay: StateFlow<MapWalkCoverageOverlay?> = walkOverlayState.coverageOverlay

    /** The looked-up place pinned by the route that owns the map, if it pins one. */
    val placeMarker: StateFlow<MapPlaceMarker?> = mapClaimCoordinator.activeClaim
        .map { it?.placeMarker }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = null
        )
    val routeEditOverlay: StateFlow<MapRouteEditOverlay?> = combine(
        routeEditOverlayState.overlay,
        mapClaimCoordinator.activeClaim
    ) { overlay, activeClaim ->
        overlay?.takeIf { activeClaim?.hiddenRouteHikeId == it.hikeId }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null
    )
    val trailDraftOverlay: StateFlow<MapTrailDraftOverlay?> = combine(
        trailDraftOverlayState.overlay,
        mapClaimCoordinator.activeClaim
    ) { overlay, activeClaim ->
        overlay?.takeIf { activeClaim?.routeKey == TrailMakerRoute }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null
    )
    val trailPlacesOverlay: StateFlow<MapTrailPlacesOverlay?> = combine(
        trailPlacesOverlayState.claims,
        mapClaimCoordinator.activeClaim
    ) { claims, activeClaim ->
        activeClaim?.routeKey?.let { claims[it]?.overlay }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null
    )
    val trailPhotosOverlay: StateFlow<MapTrailPhotosOverlay?> = combine(
        trailPhotosOverlayState.claims,
        mapClaimCoordinator.activeClaim
    ) { claims, activeClaim ->
        activeClaim?.routeKey?.let { claims[it]?.overlay }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null
    )
    val communityOverlay: StateFlow<MapCommunityOverlay?> = combine(
        communityOverlayState.overlay,
        mapClaimCoordinator.activeClaim
    ) { overlay, activeClaim ->
        overlay?.takeIf { isCommunityOverlayVisibleFor(activeClaim?.routeKey) }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null
    )
    val communitySearchPill: StateFlow<MapCommunitySearchPillState?> = combine(
        communityOverlay,
        mapClaimCoordinator.activeClaim
    ) { overlay, activeClaim ->
        val onRootBrowse = activeClaim?.routeKey == null || activeClaim.routeKey == MapHomeRoute
        if (onRootBrowse) overlay?.searchPill else null
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null
    )
    val communityMapNavigationEvent: StateFlow<CommunityMapNavigationEvent?> = communityOverlayState.navigationEvent
    val pendingPhotoRequest: StateFlow<PhotoCaptureRequest?> = photoCaptureController.pendingRequest
    val addPlaceRequest: StateFlow<Long?> = addPlaceRequestRelay.pendingRequest
    val photoAlert: StateFlow<PhotoCaptureAlert?> = photoCaptureController.alert

    // Only the requests made by a hit, never a camera move, a programmatic selection or a dismissal.
    internal val interactionHaptics = merge(
        openHikeFromMapRequest.hapticsOnChange(InteractionHaptic.TARGET_HIT),
        communityMapNavigationEvent.hapticsOnChange(InteractionHaptic.TARGET_HIT),
        trailPhotosOverlayState.pinHaptics,
        photoAlert.hapticsOnChange(InteractionHaptic.FAILED)
    )
    val searchAreaPillState: StateFlow<MapSearchAreaPillState?> = combine(
        trailPlacesOverlayState.claims,
        mapClaimCoordinator.activeClaim
    ) { claims, activeClaim ->
        activeClaim?.routeKey?.let { claims[it]?.searchAreaPill }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = null
    )

    /**
     * The hike the recording under way becomes, which places are added to. A recording on a launch
     * that could not open the library has none until a later launch saves it.
     */
    val activeRecordingHikeId: StateFlow<HikeId?> = recordingController.state
        .map(::recordingHikeId)
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = recordingHikeId(recordingController.state.value)
        )
    val walkSession: StateFlow<TrailWalkSessionState> = trailWalkController.sessionState

    /** Confirmed recording and walk changes for the shell to play as haptics; see [activityHaptics]. */
    val confirmedActivityHaptics: Flow<ActivityHaptic> =
        activityHaptics(recordingController.state, trailWalkController.sessionState)
    internal val keepsScreenOn: Flow<Boolean> = screenOnWhileUnderWay(
        settings = userSettingsRepository.userSettings,
        recording = recordingController.state,
        walk = trailWalkController.sessionState
    )
    val endWalkForRecordingPrompt: StateFlow<EndWalkForRecordingPromptState> =
        walkSwitchCoordinator.endWalkForRecordingPrompt
    val offTrailQuestion: StateFlow<OffTrailQuestion?> = walkSwitchCoordinator.offTrailQuestion
    internal val proceedToRecordingRequest: StateFlow<ProceedToRecordingRequest?> = recordingStart.screenRequest
    val recordingSession: StateFlow<RecordingSessionState> = recordingController.state
    val recordingStats: StateFlow<RecordingStatsSnapshot> = recordingController.stats
    internal val isFormOpen: Boolean
        get() = activityCapsuleCoordinator.isFormOpen

    val capsuleRecordingPrompt: StateFlow<RecordingStopPromptState> = activityCapsuleCoordinator.recordingPrompt
    val capsuleWalkPrompt: StateFlow<WalkEndPromptState> = activityCapsuleCoordinator.walkPrompt
    val capsuleWalkPermissionIssue: StateFlow<TrailWalkPermissionIssue?> =
        activityCapsuleCoordinator.walkPermissionIssue
    val isStartLost: StateFlow<Boolean> = recordingController.state
        .combine(recordingStart.screenRequest) { recording, opening -> recording.isStartLost && opening == null }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = recordingController.state.value.isStartLost
        )
    val activityEndingEvent: StateFlow<ActivityEndingEvent?> = activityCapsuleCoordinator.endingEvent
    val isRecordingActive: StateFlow<Boolean> = recordingController.state
        .map { it.holdsRecording }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = recordingController.state.value.holdsRecording
        )
    val weatherBadgeState: StateFlow<WeatherBadgeState> = weatherRepository.badgeState
    private val basemapDecision: StateFlow<MapBasemapDecision?> =
        basemapCoordinator?.decision ?: MutableStateFlow(null)

    /** The notice the map shows about its basemap: an offer of the downloaded map, or a problem. */
    val basemapNotice: StateFlow<MapBasemapNotice?> = basemapDecision
        .map { it?.notice }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = basemapDecision.value?.notice
        )
    val myLocationPermissionRequest: StateFlow<Long?> = myLocationCoordinator.permissionRequest
    val showMyLocationDeniedNotice: StateFlow<Boolean> = myLocationCoordinator.showDeniedNotice
    val firstRunTipsState: StateFlow<FirstRunTipsState> = firstRunTipsRepository.state

    /** Whether to tell the hiker this launch could not open the library and keeps it in memory. */
    val showsTemporaryLibraryNotice: StateFlow<Boolean> = temporaryLibraryNotice.asStateFlow()

    /**
     * Whether to tell the hiker that the phone has no storage left, whichever way the library opened.
     * Null until that is known, so that what comes after it waits for its turn.
     */
    val showsFullPhoneNotice: StateFlow<Boolean?> = fullPhoneNotice.asStateFlow()
    val canRecoverLibrary: StateFlow<Boolean> = recoverableLibrary.asStateFlow()
    internal val libraryNoticeChrome = LibraryNoticeChrome(
        temporaryLibrary = TemporaryLibraryChrome(
            showsNotice = showsTemporaryLibraryNotice,
            isPhoneFull = showsFullPhoneNotice,
            canRecover = canRecoverLibrary,
            recovery = libraryBackupRepository?.recoveryState ?: MutableStateFlow(LibraryRecoveryState.Idle),
            onSourcePicked = ::onRecoverySourcePicked,
            onDismiss = ::onDismissTemporaryLibraryNotice
        ),
        transfer = libraryBackupRepository?.state ?: MutableStateFlow(LibraryBackupState.Idle),
        onDismissInterruptedTransfer = { libraryBackupRepository?.dismissOutcome() }
    )
    val liveRecordingOverlay: StateFlow<MapRouteOverlay?> = recordingController.trace
        .map { snapshot -> snapshot.toLiveOverlayOrNull() }
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = null
        )

    /**
     * The hike beneath an open forecast. It claims the map itself while its screen is there, but
     * after process death only the forecast on top is made again, and it is still that hike's.
     */
    private val hikeUnderForecast = MutableStateFlow<HikeId?>(null)
    private var isPlacePhotoSweepDue = true

    init {
        // The Commons photos a dead process left behind hold nothing of the library, so they go
        // whether or not this launch opens it; this process's are in use. So do its copies of photos
        // on their way into the library, the gallery or a saved archive, those of a library backup or
        // restore (checkUnfinished), and the photos of its Add Place forms, once none of those can
        // come back (sweepAbandonedPlacePhotos).
        communityStagingManager?.let { manager -> viewModelScope.launch { manager.sweepAbandoned() } }
        photoStagingManager?.let { manager -> viewModelScope.launch { manager.sweepAbandoned() } }
        libraryBackupRepository?.checkUnfinished()
        viewModelScope.launch {
            val opening = launchCamera.initialCamera.filterNotNull().first()
            if (!hasCameraMoved) {
                cameraStateFlow.value = opening
                mapCameraTracker.update(opening)
            }
        }
        launchCamera.rememberViewpoints(cameraStateFlow)
        viewModelScope.launch { activityCapsuleCoordinator.followWalksThatEndThemselves() }
        viewModelScope.launch {
            hikeRepository.seedFixtureIfConfigured()
            // A temporary library is empty without failing, so a sweep would read every photo on
            // disk as orphaned and delete the photos of hikes that are only out of reach this launch,
            // and the first-run tips would take the hiker for a new one, which a tap on Record or
            // Make a Trail would keep for every launch after.
            val isTemporary = libraryStorage.open() == LibraryStorageState.TEMPORARY
            val isPhoneFull = libraryStorage.isPhoneFull()
            recoverableLibrary.value = isTemporary && libraryStorage.canRecoverCorruption()
            // Told only once all of it is known, so that one notice says it all.
            fullPhoneNotice.value = isPhoneFull
            temporaryLibraryNotice.value = isTemporary
            if (!isTemporary) {
                launch { observeFirstRunTipsLibrary() }
                hikeRepository.reclaimOrphanedPhotos()
            }
            launchLook.join()
        }
        viewModelScope.launch {
            offlineCountryRepository.start()
        }
        startWeatherCoordination()
        startWidgetSelectionSync()
    }

    private fun startWidgetSelectionSync() {
        val coordinator = trailWidgetSnapshotCoordinator ?: return
        coordinator.start()
        viewModelScope.launch {
            mapClaimCoordinator.activeClaim
                .map { it?.selectedHikeId }
                // Before the nulls go: a hike opened again after its screen closed is opened anew,
                // so one that was deleted and restored in between is followed again.
                .distinctUntilChanged()
                .filterNotNull()
                .collect { hikeId ->
                    coordinator.onHikeSelected(hikeId)
                }
        }
    }

    fun weatherNowEpochMillis(): Long = clock.nowEpochMillis()

    fun currentEpochMillis(): Long = clock.nowEpochMillis()

    internal val cameraCaptureTempStore: CameraCaptureTempStore?
        get() = photoCaptureController.tempStore

    /**
     * The weather of what the hiker looks at. Where they are, and the hike they are on, reach it
     * from [app.openhikes.core.location.HikeWeatherSync], which needs no screen.
     */
    private fun startWeatherCoordination() {
        val runsWeather = launchConfigHolder.current.value.runsWeather
        if (runsWeather) weatherRepository.start()
        locateHikerAtLaunch(feedsWeather = runsWeather)
        if (runsWeather) observeWeatherFocus()
    }

    /**
     * Finds the hiker once at launch, for the weather chip and for the map's opening. A fresh
     * cached fix serves both. Otherwise the chip may start from an older cached position while a
     * single fresh fix is requested as soon as location access is granted, which then moves the
     * badge and may glide the map. Never prompts for access.
     *
     * A cached position that *Background Trail Tracking* may have checked is no position here
     * ([app.openhikes.core.location.LocationsKeptOnPhone]): both then wait for the fresh fix, as on
     * a phone that knows none, beside the last reading kept and the spot the map was left at. When
     * that request ends without one, indoors or because the hiker left the app, the first position the
     * map shows the hiker at serves both instead.
     */
    private fun locateHikerAtLaunch(feedsWeather: Boolean) {
        if (!usesHikerPosition) return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val fresh = freshHikerCoordinate.await()
            // The weather chip may start from an older cached position; the map may not.
            val cached = fresh ?: locationFeed.lastKnownCoordinate()
            if (feedsWeather && cached != null) weatherRepository.defaultToHiker(cached)
            if (fresh != null) return@launch
            val coord = locationFeed.permissionStatus
                .filter { it != LocationPermissionStatus.DENIED }
                .map { locationFeed.requestFreshCoordinate() ?: myLocationCoordinator.firstShownPosition() }
                .first()
            if (feedsWeather) {
                if (cached == null) weatherRepository.defaultToHiker(coord) else weatherRepository.hikerMoved(coord)
            }
            launchCamera.onHikerLocated(coord)
        }
    }

    /**
     * My Location brings the weather back from a far trail or a place. Only the map's dot says where:
     * it is never drawn at a position that has to stay on the phone
     * ([app.openhikes.core.location.LocationsKeptOnPhone]). A recording already has the weather, and
     * moves it with its own fixes.
     */
    private fun focusWeatherOnHiker(coordinate: GeoCoordinate) {
        if (!launchConfigHolder.current.value.runsWeather || recordingSession.value.isStoppable) return
        weatherRepository.focusOnHiker(coordinate)
    }

    private fun observeWeatherFocus() {
        viewModelScope.launch {
            combine(
                mapClaimCoordinator.activeClaim.map { it?.selectedHikeId },
                hikeUnderForecast
            ) { selected, underForecast -> selected ?: underForecast }
                .distinctUntilChanged()
                .collect { hikeId ->
                    if (hikeId != null) {
                        myLocationCoordinator.onAnotherSubjectChosen()
                        val hike = hikeRepository.observeHike(hikeId).first()
                        val coords = hike?.route?.map { it.coordinate }.orEmpty()
                        if (hike != null && coords.isNotEmpty()) {
                            weatherRepository.focusOnTrail(hike.id, hike.title, coords)
                        }
                    }
                }
        }
        viewModelScope.launch {
            communityOverlay
                .map { it?.previewWeather }
                .distinctUntilChanged()
                .collect { place ->
                    if (place != null && place.name.isNotBlank()) {
                        myLocationCoordinator.onAnotherSubjectChosen()
                        weatherRepository.focusOnPlace(place.coordinate, place.name)
                    }
                }
        }
    }

    private data class ResolvedRouteLayers(
        val selectedRoutes: List<MapRouteOverlay>,
        val libraryLines: List<MapLibraryLineOverlay>,
        val coloring: RouteColoring?
    ) {
        // Settings and route layers reach the map independently. Never draw the old colors
        // while the first answer for a new setting is on its way.
        fun routesFor(setting: RouteColoring): List<MapRouteOverlay> {
            if (coloring == null || coloring == setting) return selectedRoutes
            return selectedRoutes.mapIndexed { index, route ->
                if (index == 0) route.copy(shadedStretches = emptyList()) else route
            }
        }
    }

    private data class SelectedShadingKey(
        val hikeId: HikeId,
        val route: List<RouteCoordinate>,
        val routeRevision: String,
        val elevationRevision: String,
        val coloring: RouteColoring,
        val hasZeroSurveyedDifficulty: Boolean
    )

    private val routeColoringFlow = userSettingsRepository.userSettings
        .catch { exception ->
            if (exception is IOException) {
                emit(UserSettings())
            } else {
                throw exception
            }
        }
        .map { it.routeColoring }
        .distinctUntilChanged()

    private val selectedRouteShadingFlow: Flow<RouteShading?> = combine(
        mapClaimCoordinator.activeClaim
            .map { claim ->
                if (claim == null || claim.routeKey == TrailMakerRoute) {
                    null
                } else {
                    claim.selectedHikeId?.takeIf { it != claim.hiddenRouteHikeId }
                }
            }
            .distinctUntilChanged(),
        routeColoringFlow
    ) { selectedHikeId, coloring ->
        selectedHikeId to coloring
    }.flatMapLatest { (selectedHikeId, coloring) ->
        if (selectedHikeId == null || coloring == RouteColoring.OFF) {
            flowOf<RouteShading?>(null)
        } else {
            hikeRepository.observeHike(selectedHikeId)
                .map { hike ->
                    hike?.takeIf { it.route.size > 1 }?.let {
                        val zeroSurveyed = it.difficultyBreakdown?.let { b -> b.surveyedFraction == 0.0 } == true
                        SelectedShadingKey(
                            hikeId = it.id,
                            route = it.route,
                            routeRevision = TrailWalkRecord.routeRevision(it.route),
                            elevationRevision = RouteElevationRevision.of(it.route),
                            coloring = coloring,
                            hasZeroSurveyedDifficulty = zeroSurveyed
                        )
                    }
                }
                .distinctUntilChanged { old, new ->
                    old?.hikeId == new?.hikeId &&
                        old?.routeRevision == new?.routeRevision &&
                        old?.elevationRevision == new?.elevationRevision &&
                        old?.coloring == new?.coloring &&
                        old?.hasZeroSurveyedDifficulty == new?.hasZeroSurveyedDifficulty
                }
                .transformLatest<SelectedShadingKey?, RouteShading?> { key ->
                    if (key == null || (key.coloring == RouteColoring.DIFFICULTY && key.hasZeroSurveyedDifficulty)) {
                        emit(null)
                        return@transformLatest
                    }
                    val previous = routeShadingState.shading.value
                    emit(
                        previous?.takeIf {
                            it.coloring == key.coloring &&
                                it.describes(key.hikeId, key.routeRevision, key.elevationRevision)
                        }
                    )
                    val stretches = withContext(defaultDispatcher) {
                        computeRouteShading(key.route, key.coloring)
                    }
                    emit(
                        RouteShading(
                            hikeId = key.hikeId,
                            routeRevision = key.routeRevision,
                            elevationRevision = key.elevationRevision,
                            coloring = key.coloring,
                            stretches = stretches
                        )
                    )
                }
        }
    }.onEach(routeShadingState::publish)

    private suspend fun computeRouteShading(
        route: List<RouteCoordinate>,
        coloring: RouteColoring
    ): List<RouteShadeStretch> = when (coloring) {
        RouteColoring.OFF -> emptyList()
        RouteColoring.ELEVATION -> RouteSteepness.runs(route)
        RouteColoring.DIFFICULTY -> {
            if (!trailGraphProvider.isAvailable) {
                emptyList()
            } else {
                val ctx = currentCoroutineContext()
                HikeTrailAnalysis.difficultyRuns(
                    route = route,
                    provider = trailGraphProvider,
                    allowNetwork = true,
                    checkActive = { ctx.ensureActive() }
                ).mapNotNull { run ->
                    run.category.shade?.let { shade ->
                        RouteShadeStretch(
                            shade = shade,
                            coordinates = run.coordinates,
                            joinsPrevious = run.joinsPrevious,
                            meters = run.meters
                        )
                    }
                }
            }
        }
    }

    /**
     * The selected hike's full route, the only one decoded for the map. It follows the selection
     * alone, so a hike being edited keeps its route here while the map hides it. Until a newly
     * selected hike's route has been read, the latest value is still about the hike before it.
     */
    private val selectedRouteFlow: Flow<HikeMapRoute?> = mapClaimCoordinator.activeClaim
        .map { it?.selectedHikeId }
        .distinctUntilChanged()
        .flatMapLatest { hikeId -> hikeId?.let(hikeRepository::observeMapRoute) ?: flowOf(null) }

    /**
     * The library's lines never wait for the selected hike to be read: its route and its shading
     * start with what the map last had, which is nothing at launch. Back from the background that is
     * what the map still shows, so neither is taken off it while both are read again.
     */
    private val routeOverlaysFlow = combine(
        selectedRouteFlow.onStart { emit(latestSelectedRoute) },
        hikeRepository.libraryLines,
        mapClaimCoordinator.activeClaim,
        selectedRouteShadingFlow.onStart { emit(routeShadingState.shading.value) }
    ) { latestRoute, libraryLines, activeClaim, shading ->
        val isDrawingTrail = activeClaim?.routeKey == TrailMakerRoute
        val selectedHikeId = activeClaim?.selectedHikeId
        val hiddenHikeId = activeClaim?.hiddenRouteHikeId
        val selectedRoute = latestRoute?.takeIf { it.hikeId == selectedHikeId }
        latestSelectedRoute = selectedRoute
        latestLibraryLines = libraryLines
        val selectedOverlays = if (isDrawingTrail || selectedHikeId == hiddenHikeId) {
            emptyList()
        } else {
            // Until the full route has been read, the hike is selected on the map with its thinned
            // line. A deleted hike has that line until the library's lines are read again, so it
            // leaves the map once, whether its page has closed by then or not.
            val selectedOverlay = selectedRoute?.toSelectedOverlay(shading)
                ?: libraryLines.firstOrNull { it.hikeId == selectedHikeId }?.toSelectedRouteOverlay()
            listOfNotNull(selectedOverlay)
        }
        val previewOverlays = listOfNotNull(activeClaim?.previewRoute?.takeUnless { isDrawingTrail })
        val visibleLibraryLines = if (isDrawingTrail) {
            emptyList()
        } else {
            libraryLines.filterNot { it.hikeId == selectedHikeId || it.hikeId == hiddenHikeId }
        }
        latestVisibleLibraryLines = visibleLibraryLines
        latestSelectedRouteLines = (selectedOverlays + previewOverlays).map { overlay ->
            LibraryLine(
                hikeId = overlay.hikeId,
                tintHex = overlay.tintHex,
                runs = overlay.walkedSegments
            )
        }
        ResolvedRouteLayers(
            selectedRoutes = selectedOverlays + previewOverlays,
            libraryLines = visibleLibraryLines.map { it.toMapLibraryLineOverlay() },
            coloring = shading?.coloring?.takeIf { selectedOverlays.isNotEmpty() }
        )
    }.flowOn(defaultDispatcher)

    /** This route as the map draws the selected one, with [shading] once that is of this very route. */
    private fun HikeMapRoute.toSelectedOverlay(shading: RouteShading?): MapRouteOverlay {
        val stretches = shading?.takeIf {
            it.describes(
                hikeId = hikeId,
                routeRevision = TrailWalkRecord.routeRevision(route),
                elevationRevision = RouteElevationRevision.of(route)
            )
        }?.stretches.orEmpty()
        return toMapRouteOverlay(isSelected = true, shadedStretches = stretches)
    }

    val chromeUiState: StateFlow<MapChromeUiState> = combine(
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) {
                emit(UserSettings())
            } else {
                throw exception
            }
        },
        mapClaimCoordinator.activeClaim,
        routeOverlaysFlow,
        showAttributionDialog,
        basemapDecision
    ) { settings, activeClaim, routeLayers, attributionDialogOpen, basemap ->
        val resolvedStyleId = MapStyleCatalog.style(settings.mapStyleId).id
        // The downloaded map may stand in for a chosen style that cannot draw; the credits follow
        // the map actually drawn. A decision made for an earlier choice is ignored.
        val displayedStyleId = basemap?.takeIf { it.chosenStyleId == resolvedStyleId }?.displayedStyleId
            ?: resolvedStyleId
        val defaultOverlay = MapOverlayState(
            mapStyleId = displayedStyleId,
            showsHikingRoutes = settings.showsHikingRoutes,
            distanceUnit = settings.distanceUnit,
            attribution = MapAttribution.forStyle(displayedStyleId, settings.showsHikingRoutes),
            routes = routeLayers.routesFor(settings.routeColoring),
            libraryLines = routeLayers.libraryLines,
            countryOutlines = activeClaim?.countryOutlines.orEmpty()
        )
        MapChromeUiState(
            overlayState = activeClaim?.overlayOverride ?: defaultOverlay,
            temperatureUnit = settings.units.temperature,
            showAttributionDialog = attributionDialogOpen
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = MapChromeUiState(overlayState = MapOverlayState(mapStyleId = mapStyleIdUntilRead))
    )

    /**
     * The walk's time left as the map draws it: on the walked hike's line, so only while the map
     * draws that hike's route (not another selected hike, not while the trail maker or a route edit
     * has the map), and never while a recording is under way, which outranks the walk. A thinned
     * line standing in for the route does not count: it may cut the very bend the figure is for.
     * The figure is [WalkTimeLeft.minutesLeft], the one the hike's own screen shows beside it.
     *
     * Per fix this flow alone changes; the map collects it in a leaf of its own.
     */
    val mapWalkTimeLeft: StateFlow<MapWalkTimeLeft?> = combine(
        trailWalkController.progressState.map { it.timeLeftMark }.distinctUntilChanged(),
        chromeUiState
            .map { chrome -> chrome.overlayState.routes.filterNot { it.isStandIn }.map { it.hikeId }.toSet() }
            .distinctUntilChanged(),
        isRecordingActive
    ) { mark, fullyDrawnHikeIds, recording ->
        mark?.takeIf { !recording && it.hikeId in fullyDrawnHikeIds }?.toMapWalkTimeLeft()
    }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = null
        )

    fun routeEditHandler(): RouteEditMapInteractionHandler? {
        val activeHiddenId = mapClaimCoordinator.activeClaim.value?.hiddenRouteHikeId
        val overlayHikeId = routeEditOverlayState.overlay.value?.hikeId
        return if (activeHiddenId != null && activeHiddenId == overlayHikeId) {
            routeEditOverlayState.interactionHandler
        } else {
            null
        }
    }

    fun trailDraftHandler(): TrailDraftMapInteractionHandler? =
        if (mapClaimCoordinator.activeClaim.value?.routeKey == TrailMakerRoute) {
            trailDraftOverlayState.interactionHandler
        } else {
            null
        }

    fun trailPlacesHandler(): TrailPlacesMapInteractionHandler? =
        trailPlacesOverlayState.claimFor(mapClaimCoordinator.activeClaim.value?.routeKey)?.handler

    fun trailPhotosHandler(): TrailPhotosMapInteractionHandler? =
        trailPhotosOverlayState.claimFor(mapClaimCoordinator.activeClaim.value?.routeKey)?.handler

    fun communityHandler(): CommunityMapInteractionHandler? = if (communityOverlay.value != null) {
        communityOverlayState.interactionHandler
    } else {
        null
    }

    fun onConsumeCommunityMapNavigationEvent(token: Long) {
        communityOverlayState.consumeNavigation(token)
    }

    /** Asked of the session itself: the map's handler is there only once the overlay has been built. */
    fun onStopCommunityBrowsing() {
        communitySessionStore?.stopBrowsing()
    }

    internal fun createCommunityChrome(pill: () -> MapCommunitySearchPillState?): MapCommunityChromeState =
        MapCommunityChromeState(
            searchPill = pill,
            onSearchThisArea = {
                firstRunTipsRepository.markUsed(FirstRunTip.SEARCH_THIS_AREA)
                communityOverlayState.interactionHandler?.onTapSearchThisArea()
            },
            onDismissNotice = { communityOverlayState.interactionHandler?.onDismissNotice() },
            onBrowsingSelected = ::onCommunityTabSelected,
            onStopBrowsing = ::onStopCommunityBrowsing,
            onBrowseTrailsAround = { center -> communitySessionStore?.searchAround(center) }
        )

    internal fun createWeatherState(temperatureUnit: TemperatureUnit): ShellWeatherState = ShellWeatherState(
        temperatureUnit = temperatureUnit,
        badgeStateFlow = weatherBadgeState,
        nowEpochMillisProvider = ::weatherNowEpochMillis
    )

    internal fun createBasemapChrome(): MapBasemapChromeState = MapBasemapChromeState(
        noticeFlow = basemapNotice,
        onUseDownloadedMap = ::onUseDownloadedMap,
        onDismiss = ::onDismissBasemapNotice
    )

    internal fun createTipChrome(): MapTipChromeState = MapTipChromeState(
        tipsStateFlow = firstRunTipsState,
        onCreationPillUsed = firstRunTipsRepository::onCreationPillUsed,
        onTipUsed = firstRunTipsRepository::markUsed,
        onDismissTip = firstRunTipsRepository::dismiss
    )

    fun onCommunityTabSelected() {
        firstRunTipsRepository.markUsed(FirstRunTip.COMMUNITY_TAB)
    }

    private suspend fun observeFirstRunTipsLibrary() {
        hikeRepository.hikes
            .map { CreationTipsAudience.holdsAHike(it) }
            .distinctUntilChanged()
            .collect { holdsAHike ->
                firstRunTipsRepository.onLibraryObserved(holdsAHike)
            }
    }

    internal fun createActivityChrome(walkSession: TrailWalkSessionState): MapActivityChromeState =
        MapActivityChromeState(
            recordingSessionFlow = recordingSession,
            recordingStatsFlow = recordingStats,
            recordingElapsedSecondsProvider = recordingController::elapsedSeconds,
            walkSession = walkSession,
            walkActiveSecondsProvider = trailWalkController::activeSeconds,
            shownJunctionWarnings = junctionWarnings.shown,
            onToggleJunctionWarnings = junctionWarnings::toggle,
            isRecordWaitingFlow = walkSwitchCoordinator.isRecordWaiting,
            onStop = ::onCapsuleStop,
            onTogglePause = activityCapsuleCoordinator::onTogglePause
        )

    /** Stop opens a question or ends the activity; either is newer than anything still on its way to the map. */
    private fun onCapsuleStop(controls: MapActivityCapsuleControls) {
        mapFocusGate.noteChoice()
        activityCapsuleCoordinator.onStopRequested(controls)
    }

    internal fun createActivityCapsuleDialogCallbacks(): ShellActivityCapsuleDialogCallbacks =
        ShellActivityCapsuleDialogCallbacks(
            onRecordingNameDraftChanged = activityCapsuleCoordinator::onRecordingNameDraftChanged,
            onRecordingSaveConfirmed = activityCapsuleCoordinator::onRecordingSaveConfirmed,
            onRecordingDiscardFromNameDialog = activityCapsuleCoordinator::onRecordingDiscardFromNameDialog,
            onRecordingDiscardConfirmed = activityCapsuleCoordinator::onRecordingDiscardConfirmed,
            onDismissRecordingPrompt = activityCapsuleCoordinator::onDismissRecordingPrompt,
            onWalkEndConfirmed = activityCapsuleCoordinator::onWalkEndConfirmed,
            onDismissWalkEndAsk = activityCapsuleCoordinator::onDismissWalkEndAsk,
            onDismissWalkEndRefused = activityCapsuleCoordinator::onDismissWalkEndRefused,
            onDismissWalkPhaseRefused = activityCapsuleCoordinator::onDismissWalkPhaseRefused,
            onDismissWalkPermissionIssue = activityCapsuleCoordinator::onDismissWalkPermissionIssue,
            onDismissLostStart = recordingController::dismissFailure
        )

    fun onConsumeActivityEndingEvent(token: Long) {
        activityCapsuleCoordinator.consumeEnding(token)
    }

    fun defaultAddPlaceCoordinate(hikeId: HikeId): GeoCoordinate {
        val highlight = routeHighlight.value
        return when {
            hasCameraMoved -> cameraStateFlow.value.center
            highlight != null && highlight.hikeId == hikeId -> highlight.coordinate
            else -> middleOfRoute(hikeId) ?: middleOfThinnedLine(hikeId) ?: cameraStateFlow.value.center
        }
    }

    private fun middleOfRoute(hikeId: HikeId): GeoCoordinate? = latestSelectedRoute
        ?.takeIf { it.hikeId == hikeId }
        ?.route
        ?.let { route -> route.getOrNull(route.size / 2)?.coordinate }

    /**
     * A point of the same trail for the moment before the full route has been read. Thinning keeps
     * more points where a trail bends, so on an uneven one it can be far from [middleOfRoute].
     */
    private fun middleOfThinnedLine(hikeId: HikeId): GeoCoordinate? = latestLibraryLines
        .firstOrNull { it.hikeId == hikeId }
        ?.runs
        ?.flatten()
        ?.let { points -> points.getOrNull(points.size / 2) }

    fun latestRecordingCoordinate(): GeoCoordinate? = recordingController.trace.value.lastCoordinate

    internal val mapOverlays: ShellMapOverlays by lazy {
        ShellMapOverlays(
            liveRecordingOverlayState = liveRecordingOverlay,
            walkCoverageOverlayState = walkCoverageOverlay,
            routeEditOverlayState = routeEditOverlay,
            routeEditHandlerProvider = ::routeEditHandler,
            trailDraftOverlayState = trailDraftOverlay,
            trailDraftHandlerProvider = ::trailDraftHandler,
            trailPlacesOverlayState = trailPlacesOverlay,
            trailPlacesHandlerProvider = ::trailPlacesHandler,
            trailPhotosOverlayState = trailPhotosOverlay,
            trailPhotosHandlerProvider = ::trailPhotosHandler,
            onClosePhotoPreview = {
                trailPhotosOverlayState.closeCallout(mapClaimCoordinator.activeClaim.value?.routeKey)
            },
            communityOverlayState = communityOverlay,
            communityHandlerProvider = ::communityHandler,
            hikerPositionState = myLocationCoordinator.hikerPosition,
            hikerTrackingModeState = myLocationCoordinator.trackingMode,
            placeMarkerState = placeMarker,
            walkTimeLeftState = mapWalkTimeLeft
        )
    }

    internal fun createMyLocationChrome(): MapMyLocationChromeState = MapMyLocationChromeState(
        trackingModeFlow = myLocationCoordinator.trackingMode,
        onTap = myLocationCoordinator::onButtonTap
    )

    internal fun createMyLocationPermissionCallbacks(): MyLocationPermissionCallbacks = MyLocationPermissionCallbacks(
        onPromptShown = myLocationCoordinator::onPermissionPromptShown,
        onResult = myLocationCoordinator::onPermissionResult,
        onDismissDeniedNotice = myLocationCoordinator::onDismissDeniedNotice
    )

    fun onUserCameraGesture() {
        mapCameraTracker.onUserCameraGesture()
        myLocationCoordinator.onUserCameraGesture()
        launchCamera.onHikerMovedMap()
    }

    internal fun createCameraChrome(): MapCameraChromeState = MapCameraChromeState(
        isRotatedFlow = isMapRotated,
        bearingFlow = mapBearing,
        scaleFlow = mapScale,
        onZoomIn = ::onZoomIn,
        onZoomOut = ::onZoomOut,
        onResetNorth = ::onResetNorth
    )

    internal fun createCameraActions(): ShellMapCameraActions = ShellMapCameraActions(
        onCameraChanged = ::onCameraChanged,
        onVisibleRegionChanged = ::onVisibleRegionChanged,
        onMapTap = ::onMapTap,
        onCameraCommandHandled = ::onCameraCommandHandled,
        onUserCameraGesture = ::onUserCameraGesture,
        onPinDropped = ::onPinDropped,
        mapCenter = ::mapCenter
    )

    /**
     * The hiker dropped a pin, with a long press or the map's accessibility action. Like any hand on
     * the map it stops the camera following them and spends the launch glide so a late fix cannot
     * carry the pinned spot away, and the weather follows the pin like a searched place.
     */
    fun onPinDropped(coordinate: GeoCoordinate, name: String) {
        onUserCameraGesture()
        weatherRepository.focusOnPlace(coordinate = coordinate, name = name)
    }

    /** Where the camera points now: the map's accessibility action drops its pin here. */
    fun mapCenter(): GeoCoordinate = cameraStateFlow.value.center

    internal fun createAttributionActions(openUrl: (String) -> Unit): ShellAttributionActions = ShellAttributionActions(
        onOpenAttributionDialog = ::onOpenAttributionDialog,
        onDismissAttributionDialog = ::onDismissAttributionDialog,
        onOpenUrl = openUrl
    )

    internal fun createPlacesRuntime(
        searchAreaPill: () -> MapSearchAreaPillState?,
        activeRecordingHikeId: HikeId?
    ): ShellPlacesRuntime = ShellPlacesRuntime(
        searchAreaPill = searchAreaPill,
        activeRecordingHikeId = activeRecordingHikeId,
        defaultAddPlaceCoordinateProvider = ::defaultAddPlaceCoordinate,
        latestRecordingCoordinateProvider = ::latestRecordingCoordinate
    )

    internal fun createWalkDialogs(
        endWalkForRecordingPrompt: EndWalkForRecordingPromptState,
        offTrailQuestion: OffTrailQuestion?
    ): ShellWalkDialogCallbacks = ShellWalkDialogCallbacks(
        endWalkForRecordingPrompt = endWalkForRecordingPrompt,
        offTrailQuestion = offTrailQuestion,
        onRecordTapped = ::onRecordTapped,
        onRequestEndWalkForRecording = ::onRequestEndWalkForRecording,
        onConfirmEndWalkForRecording = ::onConfirmEndWalkForRecording,
        onCancelEndWalkForRecording = ::onCancelEndWalkForRecording,
        onKeepFollowingOffTrail = ::onKeepFollowingOffTrail,
        onRecordInsteadFromOffTrail = ::onRecordInsteadFromOffTrail,
        junctionSaveFailed = junctionWarnings.saveFailed,
        onRetryJunctionSave = junctionWarnings::retry,
        onDismissJunctionSaveError = junctionWarnings::dismiss
    )

    fun syncBackStack(keysInOrder: List<Any>) {
        mapClaimCoordinator.syncBackStack(keysInOrder)
        hikeUnderForecast.value = if (keysInOrder.lastOrNull() == WeatherDetailRoute) {
            (keysInOrder.getOrNull(keysInOrder.lastIndex - 1) as? HikeDetailRoute)?.hikeId
        } else {
            null
        }
        photoCaptureController.syncBackStack(keysInOrder)
        recordingStart.onScreensShown(keysInOrder)
        activityCapsuleCoordinator.onScreensShown(keysInOrder)
        sweepAbandonedPlacePhotos(keysInOrder)
    }

    /**
     * The map is gone for good, not only turned. The next one opens on My Hikes, but a recording can
     * keep this process and its community session, whose owed search would run as that map is zoomed.
     */
    override fun onCleared() {
        recordingStart.onShellGone()
        onStopCommunityBrowsing()
    }

    /**
     * Deletes the photos an earlier process staged for a new place, once a launch, as soon as no *Add
     * Place* form is on the back stack [keysInOrder]. Android restores that stack, so a form on it at
     * launch may be one that process left, which still needs its photos, and it takes them back only
     * when it is shown: another screen may lie over it.
     */
    private fun sweepAbandonedPlacePhotos(keysInOrder: List<Any>) {
        if (!isPlacePhotoSweepDue || keysInOrder.any { it is AddHikePlaceRoute }) return
        isPlacePhotoSweepDue = false
        stagedPlacePhotoStore?.let { store -> viewModelScope.launch { store.sweepAbandoned() } }
    }

    fun onConsumeAddPlaceRequest(token: Long) {
        addPlaceRequestRelay.consume(token)
    }

    fun onConsumePhotoRequest(token: Long) {
        photoCaptureController.consumeRequest(token)
    }

    fun onDismissPhotoAlert() {
        photoCaptureController.dismissAlert()
    }

    fun onCameraCaptureFailed(alert: PhotoCaptureAlert) {
        photoCaptureController.showAlert(alert)
    }

    fun onCameraCaptureBusyChanged(busy: Boolean) {
        if (busy) {
            if (cameraReadBusyToken == null) {
                cameraReadBusyToken = photoCaptureController.acquireBusyToken()
            }
        } else {
            cameraReadBusyToken?.let { token ->
                cameraReadBusyToken = null
                photoCaptureController.releaseBusyToken(token)
            }
        }
    }

    fun onCameraPhotoCaptured(
        hikeId: HikeId,
        placeId: String?,
        bytes: ByteArray,
        fallbackCapturedAtMillis: Long,
        clockChanged: Boolean = false
    ) {
        val busyToken = photoCaptureController.acquireBusyToken()
        viewModelScope.launch {
            try {
                val saveToLibrary = try {
                    userSettingsRepository.userSettings.first().savePhotosToLibrary
                } catch (_: IOException) {
                    false
                }
                val exifCapturedAt = withContext(defaultDispatcher) {
                    PhotoMetadataCodec.readMetadata(bytes).capturedAtEpochMillis
                }
                val resolvedShutterMillis = exifCapturedAt ?: fallbackCapturedAtMillis
                // A recording places a photo by its shutter time. With the clock changed while the
                // camera was open, that time may be on either clock: no position beats a wrong one.
                val coordinate = if (clockChanged && placeId == null && isRecordingInto(hikeId)) {
                    null
                } else {
                    resolveCapturedPhotoCoordinate(hikeId, placeId, resolvedShutterMillis)
                }
                val result = hikeRepository.addCameraPhoto(
                    hikeId = hikeId,
                    rawBytes = bytes,
                    capturedAtEpochMillis = resolvedShutterMillis,
                    coordinate = coordinate,
                    placeId = placeId,
                    saveToSystemLibrary = saveToLibrary
                )
                if (result.isFailure) {
                    photoCaptureController.showAlert(PhotoCaptureAlert.CAMERA_SAVE_FAILED)
                }
            } finally {
                photoCaptureController.releaseBusyToken(busyToken)
            }
        }
    }

    fun onLibraryPhotosPicked(hikeId: HikeId, placeId: String?, uriStrings: List<String>) {
        if (uriStrings.isEmpty()) return
        val startEpoch = photoCaptureController.importCancellationEpoch.value
        val busyToken = photoCaptureController.acquireBusyToken()
        viewModelScope.launch {
            try {
                val results = hikeRepository.addPickedPhotoUris(
                    hikeId = hikeId,
                    uriStrings = uriStrings,
                    placeId = placeId,
                    fallbackCoordinate = {
                        resolveCapturedPhotoCoordinate(hikeId, placeId, shutterEpochMillis = null)
                    },
                    shouldContinue = {
                        photoCaptureController.importCancellationEpoch.value == startEpoch
                    }
                )
                if (results.any { it.isFailure } &&
                    photoCaptureController.importCancellationEpoch.value == startEpoch
                ) {
                    photoCaptureController.showAlert(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
                }
            } finally {
                photoCaptureController.releaseBusyToken(busyToken)
            }
        }
    }

    private suspend fun resolveCapturedPhotoCoordinate(
        hikeId: HikeId,
        placeId: String?,
        shutterEpochMillis: Long?
    ): GeoCoordinate? {
        val registered = photoCaptureController.subjectFor(hikeId, placeId)
        if (registered != null) {
            return registered.anchorProvider(shutterEpochMillis)
        }
        return when {
            placeId != null -> hikeRepository.observeHike(hikeId).first()
                ?.places
                ?.firstOrNull { it.id == placeId }
                ?.coordinate
            isRecordingInto(hikeId) -> recordingController.photoCoordinateAt(shutterEpochMillis)
            else -> null
        }
    }

    private fun isRecordingInto(hikeId: HikeId): Boolean =
        recordingController.state.value.let { it.isActive && it.sessionId == hikeId.value }

    fun onRecoverySourcePicked(uriString: String?) {
        if (recoverableLibrary.value && uriString != null) libraryBackupRepository?.startRecovery(uriString)
    }

    fun onDismissTemporaryLibraryNotice() {
        temporaryLibraryNotice.value = false
        fullPhoneNotice.value = false
    }

    fun onDismissWalkStartNotice() {
        trailWalkController.dismissStartNotice()
    }

    /** A walk's *Resume* on a reminder was refused; said over the trail's page that it opened. */
    fun onReminderResumeRefused() {
        activityCapsuleCoordinator.onResumeRefused()
    }

    fun onKeepFollowingOffTrail(expectedWalk: AskedWalkKey? = null) {
        walkSwitchCoordinator.onKeepFollowingOffTrail(expectedWalk)
    }

    /** The map's Record button and the home sheet's way to the recording, at any moment of a launch. */
    fun onRecordTapped() {
        mapFocusGate.noteChoice()
        walkSwitchCoordinator.onRecordTapped()
    }

    fun onRequestEndWalkForRecording() {
        mapFocusGate.noteChoice()
        walkSwitchCoordinator.onRequestEndWalkForRecording()
    }

    fun onCancelEndWalkForRecording() {
        walkSwitchCoordinator.onCancelEndWalkForRecording()
    }

    fun onConfirmEndWalkForRecording(expectedWalk: AskedWalkKey? = null) {
        walkSwitchCoordinator.onConfirmEndWalkForRecording(expectedWalk)
    }

    fun onRecordInsteadFromOffTrail(expectedWalk: AskedWalkKey? = null) {
        walkSwitchCoordinator.onRecordInsteadFromOffTrail(expectedWalk)
    }

    /**
     * Lands a Start asked for outside the recording screen where the single-authority coordinator
     * says it belongs. Only a trusted command ([startsRecording]) starts, and then the recording screen
     * asks for location access if it has to; an exported link opens the screen whose Start button the
     * hiker taps.
     *
     * The wait for that answer is the map's, as a tap on Record waits for the launch to look: a turned
     * phone keeps it, and a map closed for good ends it, so nothing starts once OpenHikes is gone.
     */
    internal fun handOffStart(coordinator: QuickSettingsRecordingCoordinator, startsRecording: Boolean) {
        viewModelScope.launch {
            when (coordinator.foregroundStartHandoff()) {
                RecordingStartHandoff.START ->
                    if (startsRecording) recordingStart.startAndShow(carrying = null) else recordingStart.show()
                RecordingStartHandoff.SHOW_RECORDING -> recordingStart.show()
                RecordingStartHandoff.CONFIRM_WALK_END -> onRequestEndWalkForRecording()
            }
        }
    }

    fun onConsumeProceedToRecordingRequest(token: Long) {
        recordingStart.consumeScreenRequest(token)
    }

    fun onZoomIn() {
        mapClaimCoordinator.requestCameraCommand(
            routeKey = MapClaimCoordinator.ROOT_CAMERA_KEY,
            command = MapCameraCommand.ZoomIn(id = mapClaimCoordinator.nextCommandId())
        )
    }

    fun onZoomOut() {
        mapClaimCoordinator.requestCameraCommand(
            routeKey = MapClaimCoordinator.ROOT_CAMERA_KEY,
            command = MapCameraCommand.ZoomOut(id = mapClaimCoordinator.nextCommandId())
        )
    }

    fun onResetNorth() {
        mapClaimCoordinator.requestCameraCommand(
            routeKey = MapClaimCoordinator.ROOT_CAMERA_KEY,
            command = MapCameraCommand.ResetNorth(id = mapClaimCoordinator.nextCommandId())
        )
    }

    fun onCameraCommandHandled(commandId: Long) {
        mapClaimCoordinator.consumeCameraCommand(commandId)
    }

    fun onCameraChanged(cameraState: MapCameraState) {
        hasCameraMoved = true
        cameraStateFlow.value = cameraState
        mapCameraTracker.update(cameraState)
    }

    fun onVisibleRegionChanged(region: MapVisibleRegion?) {
        mapCameraTracker.updateVisibleRegion(region)
    }

    /**
     * Routes a tap on the map to whatever it landed on, a community trail's line or one of the
     * hiker's own hikes, and answers whether the tap was used. A tap on bare map returns `false`.
     *
     * An open photo's preview covers part of the map, so it comes before anything the tap landed on:
     * the tap closes it, does nothing else and returns `true`, and the next one is routed as ever.
     */
    fun onMapTap(coordinate: GeoCoordinate): Boolean {
        if (trailPhotosOverlayState.closeCallout(mapClaimCoordinator.activeClaim.value?.routeKey)) return true
        mapClaimCoordinator.dispatchMapTap(coordinate)
        val communityListingId = hitCommunityRouteOnTap(coordinate)
        val hitHikeId = if (communityListingId == null) hitLibraryLineOnTap(coordinate) else null
        if (communityListingId != null) {
            communityHandler()?.onTapCommunityRoute(communityListingId)
        } else if (hitHikeId != null) {
            mapFocusGate.noteChoice()
            val nextCount = (openHikeFromMapRequestState.value?.first ?: 0) + 1
            openHikeFromMapRequestState.value = nextCount to hitHikeId
        }
        return communityListingId != null || hitHikeId != null
    }

    private fun hitCommunityRouteOnTap(coordinate: GeoCoordinate): String? {
        val overlay = communityOverlay.value
        val canHit = !recordingController.state.value.isActive &&
            overlay != null &&
            overlay.routes.isNotEmpty()
        return if (!canHit) {
            null
        } else {
            val zoom = cameraStateFlow.value.zoom
            val previewedLines = overlay.routes.filter { it.isPreviewed }.map { route ->
                LibraryLine(hikeId = HikeId(route.listingId), tintHex = route.tintHex, runs = listOf(route.coordinates))
            }
            val otherLines = overlay.routes.filterNot { it.isPreviewed }.map { route ->
                LibraryLine(hikeId = HikeId(route.listingId), tintHex = route.tintHex, runs = listOf(route.coordinates))
            }
            if (LibraryLineHitTest.nearestHikeId(coordinate, zoom, previewedLines) != null) {
                null
            } else {
                LibraryLineHitTest.nearestHikeId(coordinate, zoom, otherLines)?.value
            }
        }
    }

    private fun isCommunityOverlayVisibleFor(routeKey: Any?): Boolean = when (routeKey) {
        null,
        MapHomeRoute,
        MapModesRoute,
        is CommunityTrailPreviewRoute,
        is CommunityPhotoViewerRoute,
        is CommonsPhotoDetailRoute,
        is CommonsPhotoGroupRoute -> true
        else -> false
    }

    fun onConsumeOpenHikeFromMapRequest(requestToken: Int) {
        if (openHikeFromMapRequestState.value?.first == requestToken) {
            openHikeFromMapRequestState.value = null
        }
    }

    private fun hitLibraryLineOnTap(coordinate: GeoCoordinate): HikeId? {
        if (recordingController.state.value.isActive) return null
        val activeClaim = mapClaimCoordinator.activeClaim.value
        val canTapLines = activeClaim?.hiddenRouteHikeId == null &&
            isLibraryLineTapRoute(activeClaim?.routeKey)
        val zoom = cameraStateFlow.value.zoom
        val hitSelected = LibraryLineHitTest.nearestHikeId(coordinate, zoom, latestSelectedRouteLines) != null
        return if (canTapLines && !hitSelected) {
            LibraryLineHitTest.nearestHikeId(coordinate, zoom, latestVisibleLibraryLines)
        } else {
            null
        }
    }

    private fun isLibraryLineTapRoute(routeKey: Any?): Boolean = when (routeKey) {
        null, is HikeDetailRoute, MapModesRoute, LibraryTotalsRoute -> true
        else -> false
    }

    fun onSearchQueryChange(query: String) {
        searchQueryState.value = query
    }

    fun onClearSearch() {
        searchQueryState.value = ""
    }

    fun onOpenAttributionDialog() {
        showAttributionDialog.value = true
    }

    fun onDismissAttributionDialog() {
        showAttributionDialog.value = false
    }

    /** Shows the downloaded map while the chosen style cannot draw, leaving the choice saved. */
    fun onUseDownloadedMap() {
        val offer = basemapNotice.value as? MapBasemapNotice.OfferDownloadedMap ?: return
        basemapCoordinator?.useDownloadedMap(offer.chosenStyleId)
    }

    fun onDismissBasemapNotice(notice: MapBasemapNotice) {
        basemapCoordinator?.dismissNotice(notice)
    }

    internal fun createPhotoCaptureCallbacks(): PhotoCaptureHostCallbacks = PhotoCaptureHostCallbacks(
        onConsumeRequest = ::onConsumePhotoRequest,
        onCameraPhotoCaptured = ::onCameraPhotoCaptured,
        onCameraCaptureFailed = ::onCameraCaptureFailed,
        onLibraryPhotosPicked = ::onLibraryPhotosPicked,
        onDismissAlert = ::onDismissPhotoAlert,
        onCameraCaptureBusyChanged = ::onCameraCaptureBusyChanged,
        tempStore = cameraCaptureTempStore,
        clockMillisProvider = ::currentEpochMillis,
        clockOffsetMillisProvider = { clock.nowEpochMillis() - clock.monotonicMillis() }
    )

    fun onAppBackgrounded() {
        viewModelScope.launch {
            recordingController.flushJournal()
        }
    }

    private fun RecordingTraceSnapshot.toLiveOverlayOrNull(): MapRouteOverlay? {
        if (hikeId == null || pointCount < MINIMUM_OVERLAY_POINTS) return null
        return MapRouteOverlay.fromLiveTrace(this)
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val MINIMUM_OVERLAY_POINTS = 2
    }
}

private fun WalkTimeLeftMark.toMapWalkTimeLeft(): MapWalkTimeLeft = MapWalkTimeLeft(
    hikeId = hikeId,
    coordinate = coordinate,
    minutesLeft = WalkTimeLeft.minutesLeft(remainingSeconds)
)

private fun recordingHikeId(session: RecordingSessionState): HikeId? =
    session.sessionId?.takeIf { session.isActive && !session.libraryUnavailable }?.let(::HikeId)
