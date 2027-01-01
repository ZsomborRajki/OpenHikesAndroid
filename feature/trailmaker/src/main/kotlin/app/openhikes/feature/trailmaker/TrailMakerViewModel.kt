package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.ControlSaveOutcome
import app.openhikes.core.common.ControlSaves
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.photos.PhotoCreditNotice
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PlaceSymbolFilterSaves
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.data.TrailDraftLoadResult
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.data.TrailGraphCoverage
import app.openhikes.core.data.TrailStopGround
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapCommonsPhotoPinItem
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.PendingTrailPlanDestination
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftDroppedPin
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailDraftFoundPhotos
import app.openhikes.core.model.TrailDraftFoundPlaces
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailDraftSelection
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLeg
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegRouter
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailStopRecent
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.model.TrailStopSlot
import app.openhikes.core.model.TrailStroke
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.placesShown
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import app.openhikes.core.ui.navigation.TrailMakerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Scoped ViewModel for [TrailMakerRoute] owning draft restoration & persistence, sequential leg
 * routing, reverse stop naming, stop search, place card state, map overlay publication, and save.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
@HiltViewModel
class TrailMakerViewModel @Inject constructor(
    private val trailDraftRepository: TrailDraftRepository,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val trailLegRouter: TrailLegRouter,
    trailGraphProvider: TrailGraphProvider,
    trailGraphCoverage: TrailGraphCoverage,
    private val routeElevationSource: RouteElevationSource,
    private val stopPlaceSearchSource: StopPlaceSearchSource,
    trailStopGround: TrailStopGround,
    private val stopWords: TrailStopWords,
    private val locationFeed: LocationFeed,
    private val clock: OpenHikesClock,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailDraftOverlayState: TrailDraftOverlayState,
    private val draftWriteCoordinator: TrailDraftWriteCoordinator,
    private val placeSources: TrailMakerPlaceSources,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : ViewModel() {
    private val engine = TrailDraftEngine()
    private val feedback = InteractionHaptics()
    internal val haptics = feedback.changes
    private val uiStateFlow = MutableStateFlow(TrailMakerUiState(isRestoring = true))
    val uiState: StateFlow<TrailMakerUiState> = uiStateFlow.asStateFlow()

    /**
     * The trail's name as it is typed. It and [stopSearch] change with every letter, so they are kept
     * out of [uiState]: the stops, places and settings behind those two windows draw neither.
     */
    private val nameDraftFlow = MutableStateFlow("")
    val nameDraft: StateFlow<String> = nameDraftFlow.asStateFlow()

    /** The stop search while it is open, with what is typed in it and what that found. */
    private val stopSearchFlow = MutableStateFlow<TrailStopSearchUiState?>(null)
    val stopSearch: StateFlow<TrailStopSearchUiState?> = stopSearchFlow.asStateFlow()

    private var distanceUnit: DistanceUnit = DistanceUnit.METRIC
    private var routeColoring: RouteColoring = RouteColoring.Default
    private var savedRouteColoring: RouteColoring = RouteColoring.Default
    private var routeColoringWrite: Long = 0L
    private var hasColoringSaveError: Boolean = false
    private var currentMakerTip: FirstRunTip? = firstRunTipsRepository.state.value.currentMakerTip
    private var recentStops: List<TrailStopRecent> = emptyList()
    private var droppedPin: TrailDraftDroppedPin? = null

    /**
     * A pin dropped on the map while the stored drawing is still being read. The map takes the
     * press as soon as Trail Maker opens; the pin's card opens once the drawing is back.
     */
    private var pinDroppedWhileRestoring: TrailDraftDroppedPin? = null
    private var selection: TrailDraftSelection? = null
    private var placeCardAddress: String? = null
    private var placeCardAddressJob: Job? = null
    private var pendingPlaceShare: PendingTrailPlaceShare? = null
    private var showPlaceShareFailure: Boolean = false

    private var showCloseDialog: Boolean = false
    private var showNameDialog: Boolean = false
    private var namingStartedAtEpochMillis: Long? = null
    private var isRestoring: Boolean = true
    private var restoreFailure: TrailDraftRestoreFailure? = null
    private var startFreshFailed: Boolean = false

    /**
     * The destination this editor was opened to plan toward, claimed when it opens so it belongs to
     * this editor alone: applied once the stored drawing is read (or the hiker starts fresh), and
     * gone with the editor if it closes first, never left for the next one.
     */
    private var claimedPlanDestination: PendingTrailPlanDestination? = null
    private var isTemporaryStorage: Boolean = false

    /** The latest change, including removing the last stop, is pending or was refused. */
    private var isDrawingUnstored: Boolean = false
    private var pendingDraftWrite: Deferred<Result<Unit>>? = null
    private var isSaving: Boolean = false
    private var isClosing: Boolean = false
    private var failedExit: TrailMakerExit? = null
    private var savedHikeId: HikeId? = null
    private var closeCompleted: Boolean = false
    private var savedHikeWatch: Job? = null
    private var hasUnseenStop: Boolean = false
    private var refusal: TrailDraftRefusal? = null
    private var savePathWarning: TrailLegSnap? = null

    /**
     * The legs without a mapped path the hiker was told of as a save stopped, as they were then; see
     * [saveOnceTold]. Forgotten with the hiker's next change to the line, and when a path is asked for
     * again, but not when a finished download gives one of them a path: nobody has to be told of that.
     */
    private var toldLegs: List<TrailLeg> = emptyList()
    private var searchJob: Job? = null
    private var myLocationCoordinate: GeoCoordinate? = null
    private var myLocationJob: Job? = null
    private var hasFramedDrawing: Boolean = false
    private var shownLanguageTags: String? = null

    /**
     * Whether a leg drawn without a path follows one now that an offline area holds it, which the
     * route card says, once, until the line is next edited or cleared. Choosing another path for a
     * leg does not count.
     */
    private var followsPathsFromOfflineMaps: Boolean = false

    /** The kinds of place the app-wide chips ask for; see [TrailMakerAction.TogglePlaceKind]. */
    private var shownPlaceSymbols: Set<TrailPlaceSymbol> = TrailPointQuery.searchableSymbols.toSet()
    private var shownFilterOverrides: Map<TrailPlaceSymbol, Boolean> = emptyMap()
    private var failedFilterSymbols: Set<TrailPlaceSymbol> = emptySet()
    private var photoSaveFailed = false
    private val photoSaves = ControlSaves(viewModelScope, mapOf(Unit to ::writePhotosShown))
    private val filterSaves = PlaceSymbolFilterSaves(viewModelScope, userSettingsRepository)
    private var canSearchVisibleArea: Boolean = false
    private var publishedPlaces: PublishedPlaces? = null
    private var placeRowsCache: Pair<PlaceRowsKey, List<TrailFoundPlaceRow>>? = null

    /** Trail Maker's *Photos* chip, the app-wide choice; see [TrailMakerAction.SetPhotosShown]. */
    private var photosShown: Boolean = true
    private var photoPins: List<MapCommonsPhotoPinItem> = emptyList()
    private var photoRowsCache: Pair<PhotoRowsKey, List<TrailFoundPhotoRow>>? = null
    private val stopNamer = TrailStopNamer(
        scope = viewModelScope,
        geocoder = stopPlaceSearchSource,
        ground = trailStopGround,
        onNamed = { question, name ->
            describeStop { engine.describe(question.waypointId, question.coordinate, name) }
        },
        onMeasured = { question, height ->
            describeStop { engine.measure(question.waypointId, question.coordinate, height) }
        }
    )
    private val coverageRefresher = TrailDraftCoverageRefresher(
        scope = viewModelScope,
        engine = engine,
        trailLegRouter = trailLegRouter,
        coverage = trailGraphCoverage,
        canRefresh = { canMutateDraft },
        onRefreshed = ::onLegRefreshed
    )
    private val backgroundQueues = TrailDraftBackgroundQueues(
        scope = viewModelScope,
        engine = engine,
        trailLegRouter = trailLegRouter,
        stopNamer = stopNamer,
        coverageRefresher = coverageRefresher,
        onRoutingUpdate = ::publishAll
    )

    private var drawingEnabled = false
    private val drawing = TrailDrawingController(
        scope = viewModelScope,
        engine = engine,
        graph = trailGraphProvider,
        ground = trailStopGround,
        dispatcher = defaultDispatcher,
        onChanged = ::onDrawingChanged
    )

    private val canMutateDraft: Boolean
        get() = !isRestoring && restoreFailure == null && !isSaving && !isClosing

    private val shadingController = TrailDraftShadingController(
        scope = viewModelScope,
        engine = engine,
        trailGraphProvider = trailGraphProvider,
        defaultDispatcher = defaultDispatcher,
        canMutateDraft = { canMutateDraft },
        onStretchesUpdated = {
            publishOverlay()
            publishUiState()
        }
    )

    private val elevationController = TrailDraftElevationController(
        scope = viewModelScope,
        engine = engine,
        elevationSource = routeElevationSource,
        defaultDispatcher = defaultDispatcher,
        canMutateDraft = { canMutateDraft },
        onStateChanged = {
            publishOverlay()
            publishUiState()
        },
        onHeightsLanded = { measured ->
            shadingController.onHeightsLanded(measured)
        }
    )

    private val placeFinder = TrailDraftPlaceFinder(
        scope = viewModelScope,
        sources = placeSources,
        defaultDispatcher = defaultDispatcher,
        routeProvider = { engine.routeCoordinates },
        foundProvider = { engine.places },
        onFound = ::onPlacesFound,
        onStateChanged = ::publishPlacesAndUiState
    )

    private val photoFinder = TrailDraftPhotoFinder(
        scope = viewModelScope,
        source = placeSources.commonsPhotoSource,
        staging = placeSources.photoStaging,
        onChanged = ::onPhotosChanged
    )

    private val foundAlongLine = TrailDraftFoundAlongLine(
        scope = viewModelScope,
        engine = engine,
        defaultDispatcher = defaultDispatcher,
        onLanded = ::publishUiState
    )

    /**
     * Taps on the found places' pins. A long press on a pin opens the place too, rather than
     * dropping a pin under it: the pin takes the press before the map does.
     */
    private val placesInteractionHandler = object : TrailPlacesMapInteractionHandler {
        override fun onTapPlacePin(placeId: String) = openFoundPlace(placeId)

        override fun onTapCandidatePin(placeId: String) = openFoundPlace(placeId)
    }

    private val mapInteractionHandler = object : TrailDraftMapInteractionHandler {
        override fun onStroke(stroke: TrailStroke) {
            if (drawingEnabled && canMutateDraft && stroke.isLine) {
                droppedPin = null
                if (selection != null) selectPlace(null)
                drawing.add(stroke)
                feedback.signal(InteractionHaptic.TARGET_HIT)
            }
        }

        override fun onDropPin(coordinate: GeoCoordinate, legEnds: TrailLegEnds?) {
            if (isIdleRestoring && restoreFailure == null) {
                pinDroppedWhileRestoring = TrailDraftDroppedPin(coordinate = coordinate, legEnds = legEnds)
                return
            }
            if (!canMutateDraft || drawingEnabled) return
            droppedPin = TrailDraftDroppedPin(coordinate = coordinate, legEnds = legEnds)
            selectPlace(TrailDraftSelection.DroppedPin, InteractionHaptic.PIN_DROPPED)
        }

        override fun onTapStopPin(waypointId: String) {
            if (!canMutateDraft) return
            if (engine.waypoints.any { it.id == waypointId }) {
                selectPlace(TrailDraftSelection.Stop(waypointId))
            }
        }

        override fun onTapDroppedPin() {
            if (!canMutateDraft) return
            if (droppedPin != null) {
                selectPlace(TrailDraftSelection.DroppedPin)
            }
        }

        override fun onChooseAlternative(legIndex: Int, alternativeIndex: Int) {
            if (!canMutateDraft) return
            if (engine.chooseAlternative(legIndex, alternativeIndex)) {
                feedback.signal(InteractionHaptic.TARGET_HIT)
                firstRunTipsRepository.markUsed(FirstRunTip.MAKER_ROUTE_CHOICE)
                toldLegs = emptyList()
                // Another leg may have its part of a drawn line back.
                drawing.routeChanged()
                resolveLegs(retryingRefusals = false)
                persistDraft()
                publishAll()
            }
        }

        override fun onBeginPinDrag(index: Int): Boolean {
            if (!ownsDraftOverlay || !canMutateDraft || drawingEnabled) return false
            val started = engine.beginDrag(index)
            if (started) {
                feedback.signal(InteractionHaptic.TARGET_HIT)
                publishOverlay()
            }
            return started
        }

        override fun onMovePinDrag(coordinate: GeoCoordinate) {
            if (!ownsDraftOverlay || !canMutateDraft) return
            if (engine.moveDrag(coordinate)) publishOverlay()
        }

        override fun onEndPinDrag() {
            if (!ownsDraftOverlay || !canMutateDraft) {
                onCancelPinDrag()
                return
            }
            val moved = engine.endDrag()
            if (moved) {
                feedback.signal(InteractionHaptic.MOVED)
                firstRunTipsRepository.markUsed(FirstRunTip.MAKER_MAP_STOPS)
                commitLineAndRoute()
            } else {
                publishOverlay()
            }
        }

        override fun onCancelPinDrag() {
            if (engine.cancelDrag()) publishOverlay()
        }

        override fun onTapPhotoPin(groupId: String) {
            photoFinder.spot(groupId)?.let { openFoundPhoto(it.cover.id) }
        }
    }

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = TrailMakerRoute,
                depth = INITIAL_CLAIM_DEPTH,
                selectedHikeId = null
            )
        )
        trailDraftOverlayState.bindHandler(mapInteractionHandler)
        // The map lays its long-press surface over a drawing it has, so an empty one is shown while
        // the stored drawing is read: a pin dropped meanwhile is held and opens once it is back.
        publishOverlay()
        publishUiState()
        observeSettingsAndRecents()
        claimedPlanDestination = trailDraftOverlayState.consumePendingPlanDestination()
        restoreInitialDraft()
        viewModelScope.launch {
            // Keeps watching while the screen is in the background, so the line is current on return.
            trailGraphCoverage.revisions.collect { coverageRefresher.refresh(coverageChanged = true) }
        }
        viewModelScope.launch {
            // Coarse: emits only when the map crosses the ceiling a search may ask about.
            placeSources.cameraTracker.canSearchVisibleArea.collect { searchable ->
                canSearchVisibleArea = searchable
                publishPlacesAndUiState()
            }
        }
    }

    override fun onCleared() {
        cancelRouting()
        cancelNaming()
        cancelShading()
        cancelMyLocationLookup()
        searchJob?.cancel()
        placeCardAddressJob?.cancel()
        engine.cancelDrag()
        placeFinder.cancel()
        photoFinder.clear()
        if (!ownsDraftOverlay) return
        trailDraftOverlayState.clear()
        placeSources.overlayState.clearClaim(TrailMakerRoute)
        mapClaimCoordinator.releaseClaim(TrailMakerRoute)
    }

    fun onAction(action: TrailMakerAction) {
        when (action) {
            is TrailMakerAction.SelectTravelMode -> setTravelMode(action.mode)
            is TrailMakerAction.ToggleSnapToPaths -> setSnapsToPaths(action.enabled)
            is TrailMakerAction.SelectRouteColoring -> selectRouteColoring(action.coloring)
            TrailMakerAction.RetryRefusedLegs -> retryRefusedLegs()
            is TrailMakerAction.OpenStopSearch -> openStopSearch(action.target)
            TrailMakerAction.CloseStopSearch -> closeStopSearch()
            is TrailMakerAction.UpdateSearchQuery -> updateSearchQuery(action.query)
            is TrailMakerAction.PickSearchResult -> applySearchPick(
                coordinate = action.result.coordinate,
                name = action.result.name,
                subtitle = action.result.subtitle
            )
            is TrailMakerAction.PickRecentStop -> applySearchPick(
                coordinate = action.recent.coordinate,
                name = action.recent.name,
                subtitle = action.recent.subtitle
            )
            TrailMakerAction.PickMyLocation -> pickMyLocation()
            is TrailMakerAction.RemoveRecentStop -> removeRecentStop(action.id)
            is TrailMakerAction.Loop -> onLoopAction(action)
            is TrailMakerAction.Places -> onPlacesAction(action)
            else -> onEditingOrDialogAction(action)
        }
    }

    private fun onEditingOrDialogAction(action: TrailMakerAction) {
        when (action) {
            TrailMakerAction.ToggleDrawing -> toggleDrawing()
            is TrailMakerAction.DeleteStop -> removeStop(action.waypointId)
            is TrailMakerAction.MoveStop -> moveStop(action.waypointId, action.delta)
            TrailMakerAction.ClosePlaceCard -> selectPlace(null)
            is TrailMakerAction.PlaceShare -> onPlaceShareAction(action)
            TrailMakerAction.AddStopFromPlaceCard -> addStopFromPlaceCard()
            TrailMakerAction.RemoveDroppedPin -> removeDroppedPin()
            is TrailMakerAction.RemoveStopFromPlaceCard -> {
                if (canMutateDraft) {
                    selectPlace(null)
                    removeStop(action.waypointId)
                }
            }
            TrailMakerAction.OpenSaveDialog -> openSaveDialog()
            is TrailMakerAction.DismissTip -> firstRunTipsRepository.dismiss(action.tip)
            is TrailMakerAction.UpdateNameDraft -> {
                if (canMutateDraft) nameDraftFlow.value = action.value
            }
            else -> onDismissAction(action)
        }
    }

    private fun onPlaceShareAction(action: TrailMakerAction.PlaceShare) {
        when (action) {
            is TrailMakerAction.SharePlace -> {
                pendingPlaceShare = PendingTrailPlaceShare(title = action.title, body = action.body)
                showPlaceShareFailure = false
                publishUiState()
            }
            is TrailMakerAction.PlaceShareSheetResult -> {
                pendingPlaceShare = null
                showPlaceShareFailure = !action.opened
                publishUiState()
            }
            TrailMakerAction.DismissPlaceShareFailure -> {
                if (showPlaceShareFailure) {
                    showPlaceShareFailure = false
                    publishUiState()
                }
            }
        }
    }

    private val isIdleRestoring: Boolean
        get() = isRestoring && !isSaving && !isClosing

    private fun onDismissAction(action: TrailMakerAction) {
        when (action) {
            TrailMakerAction.DismissCloseDialog -> {
                showCloseDialog = false
                publishUiState()
            }
            TrailMakerAction.DismissNameDialog -> {
                showNameDialog = false
                publishUiState()
            }
            TrailMakerAction.DismissRefusal -> {
                refusal = null
                publishUiState()
            }
            is TrailMakerAction.PathWarning -> onPathWarningAction(action)
            TrailMakerAction.DismissCloseFailure -> {
                failedExit = null
                publishUiState()
            }
            TrailMakerAction.RetryRestore -> retryRestore()
            TrailMakerAction.StartFreshAfterRestoreFailure -> startFreshAfterRestoreFailure()
            else -> Unit
        }
    }

    /**
     * The app's language the screen is shown in. The map pins are worded here rather than by the
     * screen, so a language that changed while the drawing was open has them worded again: the
     * rows and the card follow it by themselves, and a pin left in the old one would not.
     */
    fun onLanguageShown(languageTags: String) {
        val previous = shownLanguageTags
        shownLanguageTags = languageTags
        if (previous != null && previous != languageTags && canMutateDraft) publishOverlay()
    }

    /**
     * Back from the header arrow, the system, or a request that goes back past Trail Maker. A kept
     * drawing leaves as it always has. One on temporary storage would be gone without a word, so it
     * asks the same question as Close. Back waits for a pending change or retries a refused one.
     * While a save or close is under way, Back returns false; see [TrailMakerUiState.holdsBack].
     *
     * [onBack] is called before this returns or not at all: a close that takes longer ends in
     * [TrailMakerUiState.closeCompleted], since the activity may be another one by then.
     */
    fun onBackRequested(onBack: () -> Unit): Boolean {
        val isStored = if (isTemporaryStorage) engine.isEmpty else !isDrawingUnstored
        val isAnswered = if (isStored) !isSaving && !isClosing else canMutateDraft
        when {
            !isAnswered -> Unit
            isStored -> onBack()
            isTemporaryStorage -> {
                showCloseDialog = true
                publishUiState()
            }
            else -> {
                val exit = if (engine.isEmpty) TrailMakerExit.Discard else TrailMakerExit.KeepForLater
                leave(exit, pendingDraftWrite)
            }
        }
        return isAnswered && !isClosing
    }

    /** The screen has shown why a save or a close stopped; see [TrailMakerUiState.hasUnseenStop]. */
    fun onStopSeen() {
        if (!hasUnseenStop) return
        hasUnseenStop = false
        publishUiState()
    }

    /** The screen has gone where [TrailMakerUiState.savedHikeId] or [TrailMakerUiState.closeCompleted] sent it. */
    fun consumeNavigation() {
        if (savedHikeId == null && !closeCompleted) return
        savedHikeWatch?.cancel()
        savedHikeId = null
        closeCompleted = false
        isClosing = false
        publishUiState()
    }

    /**
     * Trail Maker was asked for while other screens covered it. One that had finished meanwhile
     * opens again as a new one would: with the drawing kept for later, or an empty one. One that is
     * still drawing or saving goes on.
     */
    fun onReturnedTo() {
        if (savedHikeId == null && !closeCompleted) return
        consumeNavigation()
        drawingEnabled = false
        hasFramedDrawing = false
        // How the finished trail was made, its travel mode for one, goes with it.
        if (engine.isEmpty) engine.replace(StoredTrailDraft.Empty)
        drawing.resume()
        finishRestore(persistPendingDestination = true)
    }

    fun onCloseRequested() {
        if (!canMutateDraft) return
        if (engine.isEmpty) {
            discard()
        } else {
            showCloseDialog = true
            publishUiState()
        }
    }

    fun onDiscardTrail() {
        if (!canMutateDraft) return
        showCloseDialog = false
        discard()
    }

    /** A drawing on temporary storage was never written, so there is nothing to clear before leaving. */
    private fun discard() {
        if (isTemporaryStorage) {
            failedExit = null
            finishLeaving(TrailMakerExit.Discard, isWritten = true)
        } else {
            leave(TrailMakerExit.Discard)
        }
    }

    fun onKeepForLater() {
        if (!canMutateDraft) return
        showCloseDialog = false
        if (isTemporaryStorage) {
            failedExit = TrailMakerExit.KeepForLater
            publishUiState()
            return
        }
        leave(TrailMakerExit.KeepForLater)
    }

    /** Try Again on a close failure: finishes the same exit the hiker already chose. */
    fun onRetryClose() {
        val exit = failedExit ?: return
        if (!canMutateDraft || (isTemporaryStorage && exit == TrailMakerExit.KeepForLater)) return
        leave(exit)
    }

    fun onConfirmSave() {
        // A second tap as the name question closes is no answer to the warning that took its place.
        if (!canMutateDraft || savePathWarning != null) return
        showNameDialog = false
        startSave()
    }

    private fun startSave() {
        val madeOn = namingStartedAtEpochMillis ?: clock.nowEpochMillis()
        when {
            !engine.canBeSaved -> {
                feedback.signal(InteractionHaptic.FAILED)
                refusal = TrailDraftRefusal.TOO_SHORT
                publishUiState()
            }
            engine.isRouting || drawing.pending -> saveOnceRouted(madeOn)
            else -> saveOnceTold(madeOn)
        }
    }

    /** One answer per warning: a second tap finds it gone. */
    private fun onPathWarningAction(action: TrailMakerAction.PathWarning) {
        if (!canMutateDraft || savePathWarning == null) return
        savePathWarning = null
        when (action) {
            TrailMakerAction.SaveWithoutPath -> startSave()
            TrailMakerAction.RetryPathsAndSave -> {
                retryRefusedLegs()
                startSave()
            }
            TrailMakerAction.ShowLegsWithoutPath -> {
                publishUiState()
                // The place told of, even when a download has given its legs a path meanwhile.
                frameCoordinates(toldLegs.flatMap { it.coordinates })
            }
            TrailMakerAction.DismissPathWarning -> publishUiState()
        }
    }

    /**
     * Saves the line as it is, unless part of it follows no mapped path and the hiker has not been
     * told: that stops the save with a warning. The route card says it too, but only its header is in
     * sight at the sheet's lowest height, and a leg can fail while the name question covers all of it.
     * So it makes no difference when the leg failed: before the question, behind it, or after it.
     */
    private fun saveOnceTold(madeOn: Long) {
        val withoutPath = engine.legs.filter { it.snap.isDegraded }
        val told = toldLegs.mapTo(HashSet()) { it.ends }
        if (withoutPath.all { it.ends in told }) {
            saveDrawing(madeOn)
            return
        }
        toldLegs = withoutPath
        savePathWarning = engine.worstLegSnap
        hasUnseenStop = true
        // An area that finished downloading while the save waited is looked at now.
        coverageRefresher.refresh(coverageChanged = false)
        publishAll()
    }

    /**
     * A leg still asked of the router, often the way back *Back to Start* just added, is drawn
     * straight until it answers: the save waits for it rather than keep that line. One that comes
     * back without a mapped path stops the save; see [saveOnceTold].
     *
     * Back is held meanwhile, and a slow server can take minutes over a long leg, so the wait has a
     * limit: what has not arrived by then counts as not answered, and stops the save the same way.
     */
    private fun saveOnceRouted(madeOn: Long) {
        if (engine.cancelDrag()) publishOverlay()
        isSaving = true
        publishUiState()
        viewModelScope.launch {
            val arrived = withTimeoutOrNull(PATHS_WAIT_LIMIT_MILLIS) {
                drawing.awaitSettled()
                backgroundQueues.awaitRoutingSettled()
            }
            if (arrived == null) stopAskingForPaths()
            isSaving = false
            enqueueUnnamedStops()
            // Checked again as the drawing is now, not as it was when Save was tapped.
            if (engine.canBeSaved) {
                saveOnceTold(madeOn)
            } else {
                feedback.signal(InteractionHaptic.FAILED)
                refusal = TrailDraftRefusal.TOO_SHORT
                hasUnseenStop = true
                coverageRefresher.refresh(coverageChanged = false)
                publishUiState()
            }
        }
    }

    /** Keeps a line still being matched as it was drawn, and flags the legs that got no answer. */
    private fun stopAskingForPaths() {
        drawing.refuseUnmatched()
        backgroundQueues.refuseUnanswered()
        commitLineAndRoute()
    }

    private fun saveDrawing(madeOn: Long) {
        val titleInput = nameDraftFlow.value
        val distanceMeters = engine.distanceMeters
        val foundPlaces = placesOfShownKinds
        val foundPhotos = shownPhotos
        val rawRoute = engine.routeCoordinates
        val route = elevationController.samples?.interpolating(rawRoute) ?: rawRoute
        prepareForSave()
        // Back waits for the save, but Android can still end the screen, so the save, the clear of
        // the drawing after it and the photos it copies are not this editor's to end.
        val save = draftWriteCoordinator.enqueueSave(trailDraftRepository) {
            hikeRepository.saveDrawnTrail(
                title = titleInput,
                distanceMeters = distanceMeters,
                route = route,
                madeOnEpochMillis = madeOn,
                places = placesPassed(foundPlaces, route),
                commonsPhotos = photosPassed(foundPhotos, route)
            )
        }
        photoFinder.keepFilesFor(save)
        viewModelScope.launch {
            save.await().fold(
                onSuccess = { saved ->
                    nameDraftFlow.value = ""
                    namingStartedAtEpochMillis = null
                    isSaving = false
                    finishLeaving(TrailMakerExit.FinishSave(saved.hikeId), isWritten = saved.isDraftCleared)
                },
                onFailure = {
                    isSaving = false
                    hasUnseenStop = true
                    feedback.signal(InteractionHaptic.FAILED)
                    refusal = TrailDraftRefusal.NOT_SAVED
                    publishAll()
                    resolveLegs(retryingRefusals = false)
                    enqueueUnnamedStops()
                }
            )
        }
    }

    private val placesOfShownKinds: List<TrailPoint>
        get() = engine.places.filter { TrailDraftFoundPlaces.isShownAmong(it, shownPlaceSymbols) }

    private val shownPhotos: List<CommonsTrailPhoto>
        get() = if (photosShown) photoFinder.photos else emptyList()

    /**
     * What a save keeps of [places]: only the ones [route] passes. Measured for the line being
     * saved rather than read off the rows, which can still be about the line before it.
     */
    private suspend fun placesPassed(places: List<TrailPoint>, route: List<RouteCoordinate>): List<TrailPoint> =
        if (places.isEmpty()) {
            emptyList()
        } else {
            withContext(defaultDispatcher) {
                TrailDraftFoundPlaces.onTheLine(places, TrailPlaceOrder.anchors(places, route))
            }
        }

    /** What a save keeps of [photos]: only the ones [route] passes, pinned onto it. */
    private suspend fun photosPassed(
        photos: List<CommonsTrailPhoto>,
        route: List<RouteCoordinate>
    ): List<CommonsTrailPhoto> = if (photos.isEmpty()) {
        emptyList()
    } else {
        withContext(defaultDispatcher) { TrailDraftFoundPhotos.onTheLine(photos, route) }
    }

    /** The stop names go on being looked up: a refused save needs them, and a finished one ends that. */
    private fun prepareForSave() {
        isSaving = true
        cancelRouting()
        cancelShading()
        cancelMyLocationLookup()
        placeFinder.cancel()
        photoFinder.cancel()
        searchJob?.cancel()
        searchJob = null
        placeCardAddressJob?.cancel()
        placeCardAddressJob = null
        engine.cancelDrag()
        stopSearchFlow.value = null
        selection = null
        showCloseDialog = false
        publishAll()
    }

    private fun observeSettingsAndRecents() {
        viewModelScope.launch {
            userSettingsRepository.userSettings
                .catch { error -> if (error !is IOException) throw error }
                .collect { settings ->
                    // A stop pin's height is spoken in the chosen units, so the overlay follows them.
                    val unitChanged = distanceUnit != settings.distanceUnit
                    distanceUnit = settings.distanceUnit
                    val redrawsMap = unitChanged ||
                        routeColoring != settings.routeColoring ||
                        shownPlaceSymbols != settings.shownSearchPlaceSymbols ||
                        photosShown != settings.trailPhotosShown
                    savedRouteColoring = settings.routeColoring
                    routeColoring = settings.routeColoring
                    shownPlaceSymbols = settings.shownSearchPlaceSymbols
                    filterSaves.onStored(settings.shownSearchPlaceSymbols)
                    if (shownPlaceSymbols.isEmpty() && placeFinder.isSearching) placeFinder.cancel()
                    if (photosShown && !settings.trailPhotosShown) hidePhotos()
                    photosShown = settings.trailPhotosShown
                    photoSaves.onStored(Unit, photosShown)
                    photoSaves.dismissFailure(Unit, photosShown)
                    if (redrawsMap) {
                        publishAll()
                    } else {
                        publishUiState()
                    }
                }
        }
        viewModelScope.launch {
            combine(photoSaves.shownValues, photoSaves.failedControls) { _, failures -> failures.isNotEmpty() }
                .collect { failed ->
                    photoSaveFailed = failed
                    publishUiState()
                }
        }
        viewModelScope.launch {
            combine(filterSaves.shownValues, filterSaves.failedSymbols) { shown, failed ->
                shown to failed
            }.collect { (shown, failed) ->
                shownFilterOverrides = shown
                failedFilterSymbols = failed
                publishUiState()
            }
        }
        viewModelScope.launch {
            trailDraftRepository.recentStops.collect { list ->
                recentStops = list
                stopSearchFlow.value = stopSearchFlow.value?.copy(recents = list)
            }
        }
        viewModelScope.launch {
            firstRunTipsRepository.state
                .map { it.currentMakerTip }
                .distinctUntilChanged()
                .collect { tip ->
                    currentMakerTip = tip
                    publishUiState()
                }
        }
    }

    private fun restoreInitialDraft() {
        viewModelScope.launch {
            draftWriteCoordinator.awaitPendingWrites()
            when (val result = trailDraftRepository.loadDraft()) {
                TrailDraftLoadResult.Empty -> {
                    isTemporaryStorage = false
                    restoreFailure = null
                    finishRestore(persistPendingDestination = true)
                }
                is TrailDraftLoadResult.Loaded -> {
                    isTemporaryStorage = false
                    restoreFailure = null
                    engine.replace(result.draft)
                    if (engine.chosenLegs.isNotEmpty()) {
                        firstRunTipsRepository.markUsed(FirstRunTip.MAKER_ROUTE_CHOICE)
                    }
                    finishRestore(persistPendingDestination = true)
                }
                TrailDraftLoadResult.TemporaryStorage -> {
                    isTemporaryStorage = true
                    restoreFailure = null
                    finishRestore(persistPendingDestination = false)
                }
                is TrailDraftLoadResult.ReadFailed -> {
                    restoreFailure = TrailDraftRestoreFailure.READ_FAILED
                    isRestoring = false
                    pinDroppedWhileRestoring = null
                    publishUiState()
                }
                is TrailDraftLoadResult.Malformed -> {
                    restoreFailure = TrailDraftRestoreFailure.MALFORMED
                    isRestoring = false
                    pinDroppedWhileRestoring = null
                    publishUiState()
                }
            }
        }
    }

    private fun retryRestore() {
        if (restoreFailure == null || isRestoring || isClosing) return
        isRestoring = true
        restoreFailure = null
        startFreshFailed = false
        publishUiState()
        restoreInitialDraft()
    }

    private fun startFreshAfterRestoreFailure() {
        if (restoreFailure == null || isRestoring || isClosing) return
        isClosing = true
        startFreshFailed = false
        publishUiState()
        viewModelScope.launch {
            val cleared = draftWriteCoordinator.writeAndAwait(trailDraftRepository, StoredTrailDraft.Empty)
            isClosing = false
            if (cleared.isFailure) {
                hasUnseenStop = true
                startFreshFailed = true
                publishUiState()
                return@launch
            }
            restoreFailure = null
            isTemporaryStorage = false
            finishRestore(persistPendingDestination = true)
        }
    }

    private fun finishRestore(persistPendingDestination: Boolean) {
        val pendingDestination = claimedPlanDestination
        claimedPlanDestination = null
        if (pendingDestination != null) {
            if (engine.slots.contains(TrailStopSlot.Open(TrailStopRole.End))) {
                engine.fill(
                    role = TrailStopRole.End,
                    coordinate = pendingDestination.coordinate,
                    name = pendingDestination.name
                )
            } else {
                engine.append(
                    coordinate = pendingDestination.coordinate,
                    name = pendingDestination.name
                )
            }
            if (persistPendingDestination) persistDraft()
        }
        if (!hasFramedDrawing && engine.coordinates.isNotEmpty()) {
            hasFramedDrawing = true
            frameCoordinates(engine.coordinates)
        }
        toldLegs = emptyList()
        isRestoring = false
        val heldPin = pinDroppedWhileRestoring
        pinDroppedWhileRestoring = null
        if (heldPin != null && canMutateDraft) {
            droppedPin = heldPin
            selectPlace(TrailDraftSelection.DroppedPin, InteractionHaptic.PIN_DROPPED)
        } else {
            publishAll()
        }
        resolveLegs(retryingRefusals = false)
        enqueueUnnamedStops()
    }

    private fun toggleDrawing() {
        if (!canMutateDraft) return
        drawingEnabled = !drawingEnabled
        engine.cancelDrag()
        if (drawingEnabled) {
            droppedPin = null
            selectPlace(null)
        } else {
            publishOverlay()
            publishUiState()
        }
    }

    private fun setTravelMode(mode: TrailTravelMode) {
        if (!canMutateDraft || !engine.setTravelMode(mode)) return
        feedback.signal(InteractionHaptic.CHOICE_CHANGED)
        cancelRouting()
        drawing.routingChanged()
        commitLineAndRoute()
    }

    private fun setSnapsToPaths(enabled: Boolean) {
        if (!canMutateDraft || !engine.setSnapsToPaths(enabled)) return
        engine.cancelDrag()
        cancelRouting()
        drawing.routingChanged()
        commitLineAndRoute()
    }

    /**
     * Applies [coloring] at once and handles a failed save right here: the settings repository
     * lets DataStore's [IOException] propagate and the settings flow emits nothing for a failed
     * write, so this puts back the last saved choice and flags the error. Only the newest
     * choice's outcome counts, so an earlier write that finishes late never undoes a newer one.
     */
    private fun selectRouteColoring(coloring: RouteColoring) {
        routeColoring = coloring
        val write = ++routeColoringWrite
        publishAll()
        viewModelScope.launch {
            val saved = try {
                userSettingsRepository.setRouteColoring(coloring)
                true
            } catch (_: IOException) {
                false
            }
            if (write != routeColoringWrite) return@launch
            hasColoringSaveError = !saved
            if (saved) {
                publishUiState()
            } else {
                routeColoring = savedRouteColoring
                publishAll()
            }
        }
    }

    private fun openStopSearch(target: TrailStopSearchTarget) {
        if (!canMutateDraft) return
        selectPlace(null)
        cancelMyLocationLookup()
        locationFeed.refreshPermissionStatus()
        val prefill = when (target) {
            is TrailStopSearchTarget.Existing ->
                engine.waypoints
                    .firstOrNull { it.id == target.waypointId }
                    ?.name
                    .orEmpty()
            is TrailStopSearchTarget.Open, TrailStopSearchTarget.NewStop -> ""
        }
        val permission = locationFeed.permissionStatus.value
        val denied = permission == LocationPermissionStatus.DENIED
        val cached = if (denied) null else locationFeed.lastKnownCoordinate()
        myLocationCoordinate = cached
        stopSearchFlow.value = TrailStopSearchUiState(
            target = target,
            query = prefill,
            prefill = prefill,
            recents = recentStops,
            myLocationAvailable = cached != null,
            myLocationDenied = denied
        )
        if (!denied) {
            startMyLocationLookup(needsOneShot = cached == null)
        }
    }

    private fun startMyLocationLookup(needsOneShot: Boolean) {
        myLocationJob = viewModelScope.launch {
            launch {
                // The search can stay open while the app is closed and an arrival is confirmed on this
                // feed: those fixes stay on the phone, and a picked place does not.
                locationFeed.fixes.filter { locationFeed.mayLeavePhone(it) }.collect { fix ->
                    val coord = runCatching { GeoCoordinate(fix.latitude, fix.longitude) }.getOrNull() ?: return@collect
                    publishResolvedMyLocation(coord)
                }
            }
            if (needsOneShot) {
                lookUpMyLocation()
                // Leaving the app ends a lookup, so a search still without a position looks again once
                // its screen, which listens only while it shows, is back.
                stopSearchFlow.subscriptionCount
                    .map { it > 0 }
                    .distinctUntilChanged()
                    .dropWhile { isShown -> isShown }
                    .filter { isShown -> isShown }
                    .collect { if (myLocationCoordinate == null) lookUpMyLocation() }
            }
        }
    }

    private suspend fun lookUpMyLocation() {
        val fresh = locationFeed.requestCurrentCoordinate()
        if (fresh != null) {
            publishResolvedMyLocation(fresh)
        } else if (locationFeed.permissionStatus.value == LocationPermissionStatus.DENIED) {
            val active = stopSearchFlow.value ?: return
            stopSearchFlow.value = active.copy(myLocationAvailable = false, myLocationDenied = true)
        }
    }

    private fun publishResolvedMyLocation(coordinate: GeoCoordinate) {
        myLocationCoordinate = coordinate
        val active = stopSearchFlow.value ?: return
        if (!active.myLocationAvailable || active.myLocationDenied) {
            stopSearchFlow.value = active.copy(myLocationAvailable = true, myLocationDenied = false)
        }
    }

    private fun cancelMyLocationLookup() {
        myLocationJob?.cancel()
        myLocationJob = null
    }

    private fun closeStopSearch() {
        searchJob?.cancel()
        searchJob = null
        cancelMyLocationLookup()
        stopSearchFlow.value = null
    }

    private fun updateSearchQuery(query: String) {
        val current = stopSearchFlow.value.takeIf { canMutateDraft } ?: return
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty() || query == current.prefill) {
            stopSearchFlow.value = current.copy(
                query = query,
                results = emptyList(),
                isSearching = false,
                failure = null
            )
            return
        }
        stopSearchFlow.value = current.copy(query = query, isSearching = true, failure = null)
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MILLIS)
            // Read once, as the search goes out: the area moves with every camera frame, so nothing collects it.
            val showing = placeSources.cameraTracker.currentCommunityRegionOrNull()
            val answer = stopPlaceSearchSource.search(trimmed, showing)
            val active = stopSearchFlow.value
            if (active != null && active.query == query) {
                stopSearchFlow.value = when (answer) {
                    is TrailStopSearchAnswer.Found ->
                        active.copy(results = answer.results, isSearching = false, failure = null)
                    is TrailStopSearchAnswer.Failed ->
                        active.copy(results = emptyList(), isSearching = false, failure = answer.reason)
                }
            }
        }
    }

    private fun pickMyLocation() {
        if (!canMutateDraft) return
        val here = myLocationCoordinate ?: locationFeed.lastKnownCoordinate() ?: return
        applySearchPick(coordinate = here, name = "", subtitle = "", recordRecent = false)
    }

    private fun applySearchPick(
        coordinate: GeoCoordinate,
        name: String,
        subtitle: String,
        recordRecent: Boolean = true
    ) {
        if (!canMutateDraft) return
        val target = stopSearchFlow.value?.target ?: return
        val boundedName = HikeTitle.bounded(name).orEmpty()
        val previous = engine.waypoints
        when (target) {
            is TrailStopSearchTarget.Open -> engine.fill(target.role, coordinate, boundedName)
            is TrailStopSearchTarget.Existing -> engine.place(target.waypointId, coordinate, boundedName)
            TrailStopSearchTarget.NewStop -> {
                if (!engine.fillOpenField(coordinate, boundedName)) {
                    engine.append(coordinate, boundedName)
                }
            }
        }
        if (engine.waypoints != previous) feedback.signal(InteractionHaptic.TARGET_HIT)
        if (recordRecent && boundedName.isNotEmpty()) {
            viewModelScope.launch {
                trailDraftRepository.recordRecentStop(
                    TrailStopRecent(
                        name = boundedName,
                        subtitle = subtitle,
                        latitude = coordinate.latitude,
                        longitude = coordinate.longitude
                    )
                )
            }
        }
        stopSearchFlow.value = null
        searchJob?.cancel()
        cancelMyLocationLookup()
        commitLineAndRoute()
        if (target.landsOnAnEnd && engine.coordinates.size > 1) {
            frameCoordinates(engine.coordinates)
        } else {
            mapClaimCoordinator.requestCameraCommand(
                routeKey = TrailMakerRoute,
                command = MapCameraCommand.MoveTo(
                    id = mapClaimCoordinator.nextCommandId(),
                    center = coordinate,
                    zoom = PICKED_STOP_ZOOM
                )
            )
        }
    }

    private fun removeRecentStop(id: String) {
        if (!canMutateDraft) return
        viewModelScope.launch {
            trailDraftRepository.removeRecentStop(id)
        }
    }

    private fun removeStop(waypointId: String) {
        if (!canMutateDraft || !engine.removeById(waypointId)) return
        if (selection == TrailDraftSelection.Stop(waypointId)) selectPlace(null)
        commitLineAndRoute()
    }

    private fun moveStop(waypointId: String, delta: Int) {
        val currentIndex = if (canMutateDraft) engine.waypoints.indexOfFirst { it.id == waypointId } else -1
        if (currentIndex < 0) return
        val targetIndex = (currentIndex + delta).coerceIn(0, engine.waypoints.lastIndex)
        if (engine.moveWaypoint(currentIndex, targetIndex)) {
            feedback.signal(InteractionHaptic.MOVED)
            commitLineAndRoute()
        }
    }

    private fun selectPlace(next: TrailDraftSelection?, haptic: InteractionHaptic = InteractionHaptic.TARGET_HIT) {
        selection = next
        placeCardAddress = null
        placeCardAddressJob?.cancel()
        val coordinate = when (next) {
            TrailDraftSelection.DroppedPin -> droppedPin?.coordinate
            is TrailDraftSelection.Stop -> engine.waypoints.firstOrNull { it.id == next.waypointId }?.coordinate
            is TrailDraftSelection.Place -> engine.foundPlace(next.placeId)?.coordinate
            is TrailDraftSelection.Photo -> photoFinder.photo(next.photoId)?.coordinate
            null -> null
        }
        publishAll()
        if (coordinate != null) {
            feedback.signal(haptic)
            placeCardAddressJob = viewModelScope.launch {
                val resolved = stopPlaceSearchSource.reverseAddress(coordinate)
                if (selection == next) {
                    placeCardAddress = resolved
                    publishUiState()
                }
            }
        }
    }

    private fun addStopFromPlaceCard() {
        if (!canMutateDraft) return
        // Only the card shown: a second tap after a place's card closed must not add the pin
        // dropped before it was opened, which stays on the map under a found place's card.
        when (val chosen = selection) {
            is TrailDraftSelection.Place -> addStopFromFoundPlace(chosen.placeId)
            is TrailDraftSelection.Photo -> addStopFromPhoto(chosen.photoId)
            TrailDraftSelection.DroppedPin -> droppedPin?.let(::addStopFromDroppedPin)
            is TrailDraftSelection.Stop, null -> Unit
        }
    }

    private fun commitAddedStop() {
        feedback.signal(InteractionHaptic.TARGET_HIT)
        firstRunTipsRepository.markUsed(FirstRunTip.MAKER_MAP_STOPS)
        commitLineAndRoute()
    }

    private fun addStopFromDroppedPin(spot: TrailDraftDroppedPin) {
        selection = null
        droppedPin = null
        engine.addStop(
            coordinate = spot.coordinate,
            name = HikeTitle.bounded(spot.name).orEmpty(),
            preferredLegEnds = spot.legEnds
        )
        commitAddedStop()
    }

    private suspend fun writePhotosShown(shown: Boolean): ControlSaveOutcome = try {
        userSettingsRepository.setTrailPhotosShown(shown)
        ControlSaveOutcome.SAVED
    } catch (_: IOException) {
        ControlSaveOutcome.FAILED
    }

    private fun onPlacesAction(action: TrailMakerAction.Places) {
        when (action) {
            is TrailMakerAction.TogglePlaceKind -> filterSaves.toggle(action.symbol, action.visible)
            TrailMakerAction.RetryPlaceKindSaves -> {
                filterSaves.retryFailed()
                photoSaves.retryFailed()
            }
            TrailMakerAction.DismissPlaceKindSaveError -> {
                filterSaves.dismissFailures()
                photoSaves.dismissFailures()
            }
            is TrailMakerAction.OpenFoundPlace -> openFoundPlace(action.placeId)
            is TrailMakerAction.SetPhotosShown -> photoSaves.save(Unit, action.shown)
            is TrailMakerAction.OpenFoundPhoto -> openFoundPhoto(action.photoId)
        }
    }

    /**
     * The *Photos* chip turned off: the photos found leave the map and their files are deleted, as
     * on iOS, and a photo's card closes. Turned on again, the pill brings them back.
     */
    private fun hidePhotos() {
        photoFinder.clear()
        if (selection is TrailDraftSelection.Photo) selection = null
        onPhotosChanged()
    }

    private fun onPhotosChanged() {
        photoPins = photoFinder.spots.map { spot ->
            val cover = spot.cover
            MapCommonsPhotoPinItem(
                groupId = spot.id,
                coordinate = spot.coordinate,
                coverFilePath = cover.localFilePath,
                count = spot.count,
                spokenLabel = if (spot.count > 1) {
                    stopWords.photoCount(spot.count)
                } else {
                    PhotoCreditNotice.of(cover.credit, stopWords.photoCredit)?.line ?: stopWords.photoCount(1)
                }
            )
        }
        if (selection is TrailDraftSelection.Photo &&
            photoFinder.photo((selection as TrailDraftSelection.Photo).photoId) == null
        ) {
            selection = null
        }
        publishOverlay()
        publishPlacesAndUiState()
    }

    private fun openFoundPhoto(photoId: String) {
        if (canMutateDraft && photoFinder.photo(photoId) != null) {
            selectPlace(TrailDraftSelection.Photo(photoId))
        }
    }

    /**
     * *Add Stop* on a photo's card: a stop where the camera stood, put where the card said, and named
     * by its address as a dropped pin is, since a Commons file name is as often a camera's
     * `IMG_2041` as a place. The photo stays on the map, and is saved with the trail if the line
     * passes it.
     */
    private fun addStopFromPhoto(photoId: String) {
        val photo = photoFinder.photo(photoId) ?: return
        selection = null
        engine.addStop(
            coordinate = photo.coordinate,
            name = "",
            onLineWithinMeters = TrailDraftEngine.PLACE_ON_LINE_METERS
        )
        commitAddedStop()
    }

    /**
     * *Search This Area*: asks only when the hiker taps, about the map as it is at the tap, for the
     * kinds of place switched on and, with the *Photos* chip on, for Commons photos. Refused while
     * either search from the last tap is still out.
     */
    private fun searchVisibleArea() {
        if (!canMutateDraft || placeFinder.isSearching || photoFinder.isSearching) return
        val area = placeSources.cameraTracker.currentSearchableArea() ?: return
        if (shownPlaceSymbols.isEmpty()) {
            placeFinder.forgetNotice()
        } else {
            placeFinder.searchVisibleArea(
                symbols = shownPlaceSymbols,
                area = area
            )
        }
        if (photosShown) {
            photoFinder.search(CommunitySearchArea(center = area.center, radiusMeters = area.radiusMeters))
        }
        publishPlacesAndUiState()
    }

    /**
     * What a search found joins the drawing, each place once, and is written with it so the pins
     * come back after the app is closed in the background.
     */
    private fun onPlacesFound(found: List<TrailPoint>) {
        if (!canMutateDraft) return
        if (engine.addPlaces(found).isNotEmpty()) persistDraft()
    }

    private fun openFoundPlace(placeId: String) {
        if (canMutateDraft && engine.foundPlace(placeId) != null) {
            selectPlace(TrailDraftSelection.Place(placeId))
        }
    }

    /**
     * *Add Stop* on a found place's card: a stop named after the place, where its card said it would
     * go. A place beside a leg splits that leg, so on a loop one beside the way back goes in before
     * it. The place stays found: its pin hides under the stop, and comes back if the stop is removed.
     */
    private fun addStopFromFoundPlace(placeId: String) {
        val place = engine.foundPlace(placeId) ?: return
        selection = null
        val name = place.name.ifBlank { stopWords.placeKind(place.symbolKind) }
        engine.addStop(
            coordinate = place.coordinate,
            name = HikeTitle.bounded(name).orEmpty(),
            onLineWithinMeters = TrailDraftEngine.PLACE_ON_LINE_METERS
        )
        commitAddedStop()
    }

    private fun retryRefusedLegs() {
        if (!canMutateDraft) return
        toldLegs = emptyList()
        resolveLegs(retryingRefusals = true)
    }

    private fun onLoopAction(action: TrailMakerAction.Loop) {
        when (action) {
            is TrailMakerAction.SetReturnsToStart -> setReturnsToStart(action.returns)
            TrailMakerAction.CloseLoopFromPlaceCard -> closeLoopFromPlaceCard()
        }
    }

    /**
     * Closes the route into a loop or opens it again: *Back to Start* and its remove button. The way
     * back is a leg like the others, so it is routed over the trail graph the same way.
     */
    private fun setReturnsToStart(returns: Boolean) {
        if (!canMutateDraft || !engine.setReturnsToStart(returns)) return
        feedback.signal(InteractionHaptic.TARGET_HIT)
        commitLineAndRoute()
    }

    /**
     * *Close Loop* on the card of a pin dropped beside the start, which then has nothing left to
     * mark, or on the start's own card. Checked against the drawing as it is now, not as the card
     * was drawn.
     */
    private fun closeLoopFromPlaceCard() {
        if (!canMutateDraft) return
        val closes = when (val current = selection) {
            TrailDraftSelection.DroppedPin -> droppedPin?.let { engine.closesLoop(it.coordinate) } == true
            is TrailDraftSelection.Stop ->
                engine.offersReturnToStart && engine.waypoints.firstOrNull()?.id == current.waypointId
            is TrailDraftSelection.Place -> engine.foundPlace(current.placeId)?.let {
                engine.closesLoop(it.coordinate)
            } ==
                true
            is TrailDraftSelection.Photo -> photoFinder.photo(current.photoId)?.let {
                engine.closesLoop(it.coordinate)
            } == true
            null -> false
        }
        if (!closes) return
        if (selection == TrailDraftSelection.DroppedPin) droppedPin = null
        selection = null
        setReturnsToStart(true)
    }

    private fun removeDroppedPin() {
        if (!canMutateDraft) return
        if (selection == TrailDraftSelection.DroppedPin) selection = null
        droppedPin = null
        publishAll()
    }

    /**
     * Save on a drawing that already is a hike, one whose drawing storage refused to clear, asks to
     * finish that clear instead of adding a second copy to My Hikes.
     */
    private fun openSaveDialog() {
        if (!canMutateDraft) return
        val savedAs = draftWriteCoordinator.savedStillStored
        if (savedAs == null) {
            askForName()
            return
        }
        viewModelScope.launch {
            val isAlreadySaved = isExactlySavedAs(savedAs)
            if (!canMutateDraft) return@launch
            if (isAlreadySaved) {
                failedExit = TrailMakerExit.FinishSave(savedAs)
                publishUiState()
            } else {
                askForName()
            }
        }
    }

    /**
     * Whether clearing the drawing would lose nothing: [hikeId] is still in My Hikes and has all that
     * a save would write now. Its line is point for point the one on screen, with no path left to
     * arrive, and the places and photos a save would keep are among its own. In any doubt the
     * drawing is a new trail, since a hike saved twice can be deleted and a drawing cleared is gone.
     *
     * The hike is read last and nothing suspends after it, so one deleted while the places and photos
     * were placed on the line is not taken for saved, nor is a drawing that changed meanwhile.
     */
    private suspend fun isExactlySavedAs(hikeId: HikeId): Boolean {
        val drawn = savableNow()
        val places = placesPassed(drawn.places, drawn.line)
        val photos = photosPassed(drawn.photos, drawn.line)
        val hike = hikeRepository.observeHike(hikeId).first() ?: return false
        val savedPhotoPages = hike.photos.mapNotNullTo(HashSet()) { it.license?.sourceUrl }
        return drawn.isSettled &&
            drawn == savableNow() &&
            hike.route.map { it.coordinate } == drawn.line.map { it.coordinate } &&
            places.all { place -> hike.places.any { it.isSavedFrom(place) } } &&
            photos.all { it.credit.license.sourceUrl in savedPhotoPages }
    }

    private fun savableNow() = SavableDrawing(
        line = engine.routeCoordinates,
        places = placesOfShownKinds,
        photos = shownPhotos,
        isSettled = !engine.isRouting && !drawing.pending
    )

    /** A saved place has an id of its own, so it is told by what it is and where it stands. */
    private fun TrailPoint.isSavedFrom(found: TrailPoint): Boolean = osm?.elementKey == found.osm?.elementKey &&
        coordinate == found.coordinate &&
        symbol == found.symbol

    private fun askForName() {
        val now = clock.nowEpochMillis()
        namingStartedAtEpochMillis = now
        nameDraftFlow.value = ""
        savePathWarning = null
        showNameDialog = true
        publishUiState()
    }

    /**
     * Writes what [exit] leaves behind and only then leaves. The drawing stays in memory until the
     * write lands, and edits are frozen meanwhile so nothing is written after it. A refused write
     * keeps Trail Maker open on the drawing, rather than reopening an older one later or bringing
     * back one that was discarded or saved.
     *
     * Back can use the current drawing's [pendingWrite]. Once refused, it needs a fresh write.
     */
    private fun leave(exit: TrailMakerExit, pendingWrite: Deferred<Result<Unit>>? = null) {
        val snapshot = when (exit) {
            TrailMakerExit.KeepForLater -> engine.toStoredDraft()
            TrailMakerExit.Discard, is TrailMakerExit.FinishSave -> StoredTrailDraft.Empty
        }
        drawing.pause()
        isClosing = true
        failedExit = null
        publishUiState()
        viewModelScope.launch {
            // Asked again now that the drawing cannot change: the question may have stood open while
            // a path arrived or the hike was deleted.
            if (exit is TrailMakerExit.FinishSave && !isExactlySavedAs(exit.hikeId)) {
                isClosing = false
                hasUnseenStop = true
                drawing.resume()
                enqueueUnnamedStops()
                askForName()
                return@launch
            }
            val written = pendingWrite?.await() ?: draftWriteCoordinator.writeAndAwait(trailDraftRepository, snapshot)
            finishLeaving(exit, isWritten = written.isSuccess)
        }
    }

    /**
     * Leaves by [exit] once what it leaves behind [isWritten], or stays and says it was refused.
     *
     * Leaving is state for the screen to act on, and not a callback kept since the tap: the activity
     * may have been recreated meanwhile, with a back stack of its own. Until the screen has gone
     * ([consumeNavigation]) nothing is edited and Back waits, as during the write.
     */
    private fun finishLeaving(exit: TrailMakerExit, isWritten: Boolean) {
        isClosing = isWritten
        if (!isWritten) {
            if (exit is TrailMakerExit.FinishSave) feedback.signal(InteractionHaptic.FAILED)
            drawing.resume()
            hasUnseenStop = true
            failedExit = exit
            publishAll()
            resolveLegs(retryingRefusals = false)
            enqueueUnnamedStops()
            return
        }
        // Whatever an earlier write refused, what is stored now is what this leaves behind.
        pendingDraftWrite = null
        isDrawingUnstored = false
        when (exit) {
            TrailMakerExit.KeepForLater -> {
                closeCompleted = true
                publishUiState()
            }
            TrailMakerExit.Discard -> {
                closeCompleted = true
                clearDraftState()
            }
            is TrailMakerExit.FinishSave -> {
                feedback.signal(InteractionHaptic.SUCCEEDED)
                savedHikeId = exit.hikeId
                clearDraftState()
                closeOnceDeleted(exit.hikeId)
            }
        }
    }

    /**
     * A screen that covers Trail Maker can delete the saved hike before this one is back to open it.
     * There is only Trail Maker left to close then.
     */
    private fun closeOnceDeleted(hikeId: HikeId) {
        savedHikeWatch = viewModelScope.launch {
            hikeRepository.observeHike(hikeId)
                .catch { error -> if (error !is IOException) throw error }
                .collect { hike ->
                    if (hike == null) {
                        savedHikeId = null
                        closeCompleted = true
                        publishUiState()
                    }
                }
        }
    }

    private fun clearDraftState() {
        drawing.clear()
        cancelRouting()
        cancelNaming()
        shadingController.reset()
        elevationController.reset()
        cancelMyLocationLookup()
        droppedPin = null
        selection = null
        placeCardAddress = null
        stopSearchFlow.value = null
        followsPathsFromOfflineMaps = false
        placeFinder.cancel()
        photoFinder.clear()
        photoPins = emptyList()
        engine.clear()
        foundAlongLine.reset()
        if (ownsDraftOverlay) {
            trailDraftOverlayState.clearOverlay()
            placeSources.overlayState.clearClaim(TrailMakerRoute)
        }
        publishedPlaces = null
        publishUiState()
    }

    /** Matching can split the leg under an open card. Keep its preview and Add Stop on the same leg. */
    private fun onDrawingChanged() {
        val pin = droppedPin
        if (pin?.legEnds != null && engine.legIndex(pin.legEnds) == null) {
            val nearest = engine.nearestLeg(pin.coordinate)
            droppedPin = pin.copy(legEnds = nearest?.let { engine.legs[it.index].ends })
        }
        commitLineAndRoute()
    }

    private fun commitLineAndRoute() {
        followsPathsFromOfflineMaps = false
        drawing.routeChanged()
        toldLegs = emptyList()
        persistDraft()
        resolveLegs(retryingRefusals = false)
        publishAll()
        enqueueUnnamedStops()
    }

    private fun persistDraft() {
        if (restoreFailure != null || isTemporaryStorage) return
        val write = draftWriteCoordinator.enqueueWrite(trailDraftRepository, engine.toStoredDraft())
        pendingDraftWrite = write
        isDrawingUnstored = true
        viewModelScope.launch {
            val written = write.await()
            if (pendingDraftWrite !== write) return@launch
            pendingDraftWrite = null
            isDrawingUnstored = written.isFailure
            publishUiState()
        }
    }

    private fun resolveLegs(retryingRefusals: Boolean) {
        backgroundQueues.resolveLegs(retryingRefusals)
    }

    private fun cancelRouting() {
        backgroundQueues.cancelRouting()
    }

    private fun enqueueUnnamedStops() {
        backgroundQueues.enqueueUnnamedStops()
    }

    private fun cancelNaming() {
        backgroundQueues.cancelNaming()
    }

    /**
     * Lands a name or a height the namer found. Nothing a hiker did is undone: the draft refuses an
     * answer for a stop that was named, moved, or deleted since it was asked about, and nothing
     * lands while the drawing is being restored, saved, or closed. The namer keeps an answer that came
     * then, and [enqueueUnnamedStops] lands it once the drawing can be edited again.
     */
    private fun describeStop(write: () -> Boolean) {
        if (canMutateDraft && write()) {
            persistDraft()
            publishAll()
        }
    }

    /**
     * A leg asked again after an offline area finished downloading has a new line. Distance, time,
     * climb and shading follow it through [publishAll], and the stops at its ends look again for
     * the path they are on. The camera stays where the hiker left it.
     */
    private fun onLegRefreshed(ends: TrailLegEnds, followsPath: Boolean) {
        if (followsPath) followsPathsFromOfflineMaps = true
        stopNamer.lookAgainForTrails(engine.waypoints, ends)
        publishAll()
    }

    private fun frameCoordinates(coordinates: List<GeoCoordinate>) {
        val bounds = GeoBoundingBox.from(coordinates) ?: return
        mapClaimCoordinator.requestCameraCommand(
            routeKey = TrailMakerRoute,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = bounds
            )
        )
    }

    private fun publishAll() {
        shadingController.refresh()
        elevationController.refresh()
        publishOverlay()
        publishPlaces()
        publishUiState()
    }

    private fun publishPlacesAndUiState() {
        publishPlaces()
        publishUiState()
    }

    /**
     * The found places' pins and *Search This Area* on the map, under Trail Maker's route key so
     * they leave the map with the maker and give way to a screen pushed over it. Not on a pin drag's
     * every move: the pins only change when the stops, the places or the chips do. The rows in the
     * sheet are measured again here too, for the same reason; see [TrailDraftFoundAlongLine].
     */
    private fun publishPlaces() {
        foundAlongLine.refresh(shownPlaceSymbols, photoFinder.photos)
        val pins = engine.placesShown(shownPlaceSymbols).map { place ->
            MapPlacePin(
                id = place.id,
                coordinate = place.coordinate,
                symbol = place.symbolKind,
                name = place.name,
                isCandidate = true
            )
        }
        val isSearching = placeFinder.isSearching || photoFinder.isSearching
        val pill = PublishedPill(
            isVisible = (placeFinder.isAvailable && shownPlaceSymbols.isNotEmpty()) ||
                (photoFinder.isAvailable && photosShown),
            isSearching = isSearching,
            isEnabled = canSearchVisibleArea && !isSearching && canMutateDraft
        )
        val next = PublishedPlaces(pins, pill)
        if (next == publishedPlaces) return
        publishedPlaces = next
        if (!ownsDraftOverlay) return
        placeSources.overlayState.setClaim(
            TrailPlacesClaim(
                routeKey = TrailMakerRoute,
                overlay = MapTrailPlacesOverlay(candidates = pins),
                handler = placesInteractionHandler,
                searchAreaPill = MapSearchAreaPillState(
                    isVisible = pill.isVisible,
                    isSearching = pill.isSearching,
                    isEnabled = pill.isEnabled,
                    onSearchArea = ::searchVisibleArea
                )
            )
        )
    }

    private fun placesUiState(): TrailMakerPlacesState {
        val key = PlaceRowsKey(foundAlongLine.places, shownPlaceSymbols, engine.coordinates)
        val rows = placeRowsCache?.takeIf { it.first == key }?.second
            ?: foundPlaceRows(engine, shownPlaceSymbols, key.found).also { placeRowsCache = key to it }
        val photoKey = PhotoRowsKey(photoFinder.spots, foundAlongLine.photos)
        val photoRows = photoRowsCache?.takeIf { it.first == photoKey }?.second
            ?: foundPhotoRows(photoKey.spots, photoKey.passed).also { photoRowsCache = photoKey to it }
        return TrailMakerPlacesState(
            isAvailable = placeFinder.isAvailable || photoFinder.isAvailable,
            shownSymbols = filterSaves.resolveShownSymbols(shownPlaceSymbols, shownFilterOverrides),
            failedSymbols = failedFilterSymbols,
            isSearching = placeFinder.isSearching || photoFinder.isSearching,
            canSearchArea = canSearchVisibleArea,
            notice = TrailPlaceSearchNotices.combined(
                places = placeFinder.notice,
                photos = photoFinder.answer.takeIf { photosShown },
                placesAsked = placeFinder.isAvailable && shownPlaceSymbols.isNotEmpty()
            ),
            rows = rows,
            photosAvailable = photoFinder.isAvailable,
            photosShown = photoSaves.shownValue(Unit, photosShown),
            photoSaveFailed = photoSaveFailed,
            photoRows = photoRows
        )
    }

    private val ownsDraftOverlay: Boolean
        get() = trailDraftOverlayState.interactionHandler === mapInteractionHandler

    private fun publishOverlay() {
        drawing.updateDrag()
        if (!ownsDraftOverlay) return
        trailDraftOverlayState.show(
            TrailMakerOverlayBuilder.build(
                drawing = drawingEnabled,
                engine = engine,
                stopLine = TrailStopLine(stopWords, distanceUnit),
                droppedPin = droppedPin,
                selection = selection,
                photoSpot = selectedPhoto()?.coordinate,
                photoPins = photoPins,
                shadedStretches = shadingController.activeStretches(
                    routeColoring = routeColoring,
                    elevationAvailable = routeElevationSource.isAvailable
                ),
                climb = elevationController.summary?.toRouteClimb()
            )
        )
    }

    private fun publishUiState() {
        uiStateFlow.value = TrailMakerUiStateMapper.map(
            TrailMakerUiProjectionInput(
                drawing = drawingEnabled,
                engine = engine,
                distanceUnit = distanceUnit,
                routeColoring = routeColoring,
                hasColoringSaveError = hasColoringSaveError,
                hasOfferedShading = shadingController.hasOffered,
                isElevationAvailable = routeElevationSource.isAvailable,
                elevationSummary = elevationController.summary,
                isMeasuringElevation = elevationController.isMeasuring,
                canSnapToPaths = trailLegRouter.supportsMode(engine.travelMode),
                isRestoring = isRestoring,
                restoreFailure = restoreFailure,
                startFreshFailed = startFreshFailed,
                isTemporaryStorage = isTemporaryStorage,
                isDrawingUnstored = isDrawingUnstored,
                isSaving = isSaving,
                isClosing = isClosing,
                closeFailure = when (val exit = failedExit) {
                    TrailMakerExit.KeepForLater -> if (isTemporaryStorage) {
                        TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY
                    } else {
                        TrailDraftCloseFailure.KEEP_FOR_LATER
                    }
                    else -> exit?.failure
                },
                savedHikeId = savedHikeId,
                closeCompleted = closeCompleted,
                hasUnseenStop = hasUnseenStop,
                showCloseDialog = showCloseDialog,
                showNameDialog = showNameDialog,
                namingStartedAtEpochMillis = namingStartedAtEpochMillis,
                refusal = refusal,
                savePathWarning = savePathWarning,
                droppedPin = droppedPin,
                selection = selection,
                placeCardAddress = placeCardAddress,
                pendingPlaceShare = pendingPlaceShare,
                showPlaceShareFailure = showPlaceShareFailure,
                currentMakerTip = currentMakerTip,
                followsPathsFromOfflineMaps = followsPathsFromOfflineMaps,
                places = placesUiState(),
                photoCard = selectedPhoto()?.let { photo ->
                    TrailPhotoCardInput(photo = photo, spot = photoFinder.spotOf(photo.id))
                }
            )
        )
    }

    private fun selectedPhoto(): CommonsTrailPhoto? =
        (selection as? TrailDraftSelection.Photo)?.let { photoFinder.photo(it.photoId) }

    private fun cancelShading() {
        shadingController.cancel()
        elevationController.cancel()
    }

    /** A way of leaving Trail Maker, kept after a refused write so Try Again can finish it. */
    private sealed interface TrailMakerExit {
        val failure: TrailDraftCloseFailure

        data object KeepForLater : TrailMakerExit {
            override val failure = TrailDraftCloseFailure.KEEP_FOR_LATER
        }

        data object Discard : TrailMakerExit {
            override val failure = TrailDraftCloseFailure.DISCARD
        }

        data class FinishSave(val hikeId: HikeId) : TrailMakerExit {
            override val failure = TrailDraftCloseFailure.CLEAR_AFTER_SAVE
        }
    }

    /**
     * What a save started now would be made from, and whether a path is still to arrive: of [places]
     * and [photos] it keeps the ones [line] passes.
     */
    private data class SavableDrawing(
        val line: List<RouteCoordinate>,
        val places: List<TrailPoint>,
        val photos: List<CommonsTrailPhoto>,
        val isSettled: Boolean
    )

    private data class PublishedPill(val isVisible: Boolean, val isSearching: Boolean, val isEnabled: Boolean)

    private data class PublishedPlaces(val pins: List<MapPlacePin>, val pill: PublishedPill)

    private data class PhotoRowsKey(val spots: List<CommonsAreaPhotoGroup>, val passed: Map<String, Boolean>)

    private data class PlaceRowsKey(
        val found: FoundPlacesAlongLine,
        val shown: Set<TrailPlaceSymbol>,
        val stops: List<GeoCoordinate>
    )

    internal companion object {
        /** How long a save waits for paths still being asked for before it stops; see [saveOnceRouted]. */
        const val PATHS_WAIT_LIMIT_MILLIS = 15_000L
        private const val INITIAL_CLAIM_DEPTH = 1
        private const val SEARCH_DEBOUNCE_MILLIS = 250L
        private const val PICKED_STOP_ZOOM = 14.0
    }
}
