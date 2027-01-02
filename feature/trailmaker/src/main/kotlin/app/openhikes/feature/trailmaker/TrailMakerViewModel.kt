package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.data.TrailDraftLoadResult
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.data.TrailGraphCoverage
import app.openhikes.core.data.TrailStopGround
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PendingTrailPlanDestination
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftDroppedPin
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailDraftSelection
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegRouter
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStopSlot
import app.openhikes.core.model.TrailStroke
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.foundPlaceShown
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import app.openhikes.core.ui.navigation.TrailMakerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Scoped ViewModel for [TrailMakerRoute] owning draft restoration & persistence, sequential leg
 * routing, reverse stop naming, place card state, and map overlay publication. The stop search is the
 * [TrailStopSearchController]'s, the places and photos found the [TrailDraftFoundController]'s, and
 * saving and leaving the [TrailDraftExit]'s.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
@HiltViewModel
class TrailMakerViewModel @Inject constructor(
    private val trailDraftRepository: TrailDraftRepository,
    hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val trailLegRouter: TrailLegRouter,
    trailGraphProvider: TrailGraphProvider,
    trailGraphCoverage: TrailGraphCoverage,
    private val routeElevationSource: RouteElevationSource,
    private val stopPlaceSearchSource: StopPlaceSearchSource,
    trailStopGround: TrailStopGround,
    private val stopWords: TrailStopWords,
    locationFeed: LocationFeed,
    clock: OpenHikesClock,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailDraftOverlayState: TrailDraftOverlayState,
    private val draftWriteCoordinator: TrailDraftWriteCoordinator,
    placeSources: TrailMakerPlaceSources,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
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
    val nameDraft: StateFlow<String>
        get() = exit.nameDraft

    /** The stop search while it is open, with what is typed in it and what that found. */
    val stopSearch: StateFlow<TrailStopSearchUiState?>
        get() = stopSearchController.state

    private var distanceUnit: DistanceUnit = DistanceUnit.METRIC
    private var routeColoring: RouteColoring = RouteColoring.Default
    private var savedRouteColoring: RouteColoring = RouteColoring.Default
    private var routeColoringWrite: Long = 0L
    private var hasColoringSaveError: Boolean = false
    private var currentMakerTip: FirstRunTip? = firstRunTipsRepository.state.value.currentMakerTip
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
    private var hasFramedDrawing: Boolean = false
    private var shownLanguageTags: String? = null

    /**
     * Whether a leg drawn without a path follows one now that an offline area holds it, which the
     * route card says, once, until the line is next edited or cleared. Choosing another path for a
     * leg does not count.
     */
    private var followsPathsFromOfflineMaps: Boolean = false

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
        get() = !isRestoring && restoreFailure == null && !exit.state.isBusy

    private val stopSearchController = TrailStopSearchController(
        scope = viewModelScope,
        engine = engine,
        searchSource = stopPlaceSearchSource,
        draftRepository = trailDraftRepository,
        locationFeed = locationFeed,
        cameraTracker = placeSources.cameraTracker,
        haptics = feedback,
        canMutateDraft = { canMutateDraft },
        onPicked = ::onStopPicked
    )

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

    private val foundController = TrailDraftFoundController(
        scope = viewModelScope,
        engine = engine,
        sources = placeSources,
        userSettingsRepository = userSettingsRepository,
        stopWords = stopWords,
        defaultDispatcher = defaultDispatcher,
        canMutateDraft = { canMutateDraft },
        ownsMap = { ownsDraftOverlay },
        onOpened = { selectPlace(it) },
        onPlacesAdded = ::persistDraft,
        onPhotosChanged = ::onFoundPhotosChanged,
        onStateChanged = ::publishUiState
    )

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
                exit.forgetToldLegs()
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
            foundController.openSpot(groupId)
        }
    }

    private val exitHost = object : TrailDraftExit.Host {
        override val canMutateDraft: Boolean
            get() = this@TrailMakerViewModel.canMutateDraft

        override val isTemporaryStorage: Boolean
            get() = this@TrailMakerViewModel.isTemporaryStorage

        override fun cancelDrag() {
            if (engine.cancelDrag()) publishOverlay()
        }

        /** The stop names go on being looked up: a refused save needs them, and a finished one ends that. */
        override fun onSaveStarted() {
            cancelRouting()
            cancelShading()
            stopSearchController.close()
            foundController.cancelSearches()
            placeCardAddressJob?.cancel()
            placeCardAddressJob = null
            engine.cancelDrag()
            selection = null
            publishAll()
        }

        override fun onLineChanged() = commitLineAndRoute()

        override fun onEditingAgain() {
            drawing.resume()
            publishAll()
            resolveLegs(retryingRefusals = false)
            enqueueUnnamedStops()
        }

        override fun onDrawingGone() = clearDraftState()

        override fun frame(coordinates: List<GeoCoordinate>) = frameCoordinates(coordinates)

        override fun onStateChanged() = publishUiState()
    }

    private val exit = TrailDraftExit(
        scope = viewModelScope,
        engine = engine,
        draftRepository = trailDraftRepository,
        hikeRepository = hikeRepository,
        writeCoordinator = draftWriteCoordinator,
        clock = clock,
        haptics = feedback,
        defaultDispatcher = defaultDispatcher,
        drawing = drawing,
        backgroundQueues = backgroundQueues,
        elevation = elevationController,
        found = foundController,
        host = exitHost
    )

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
        foundController.observeSearchableArea()
    }

    override fun onCleared() {
        cancelRouting()
        cancelNaming()
        cancelShading()
        stopSearchController.cancel()
        placeCardAddressJob?.cancel()
        engine.cancelDrag()
        foundController.reset()
        if (!ownsDraftOverlay) return
        trailDraftOverlayState.clear()
        foundController.leaveMap()
        mapClaimCoordinator.releaseClaim(TrailMakerRoute)
    }

    fun onAction(action: TrailMakerAction) {
        when (action) {
            is TrailMakerAction.SelectTravelMode -> setTravelMode(action.mode)
            is TrailMakerAction.ToggleSnapToPaths -> setSnapsToPaths(action.enabled)
            is TrailMakerAction.SelectRouteColoring -> selectRouteColoring(action.coloring)
            TrailMakerAction.RetryRefusedLegs -> retryRefusedLegs()
            is TrailMakerAction.OpenStopSearch -> openStopSearch(action.target)
            TrailMakerAction.CloseStopSearch -> stopSearchController.close()
            is TrailMakerAction.UpdateSearchQuery -> stopSearchController.updateQuery(action.query)
            is TrailMakerAction.PickSearchResult -> stopSearchController.pick(
                coordinate = action.result.coordinate,
                name = action.result.name,
                subtitle = action.result.subtitle
            )
            is TrailMakerAction.PickRecentStop -> stopSearchController.pick(
                coordinate = action.recent.coordinate,
                name = action.recent.name,
                subtitle = action.recent.subtitle
            )
            TrailMakerAction.PickMyLocation -> stopSearchController.pickMyLocation()
            is TrailMakerAction.RemoveRecentStop -> stopSearchController.removeRecent(action.id)
            is TrailMakerAction.Loop -> onLoopAction(action)
            is TrailMakerAction.Places -> foundController.onAction(action)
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
            is TrailMakerAction.DismissTip -> firstRunTipsRepository.dismiss(action.tip)
            TrailMakerAction.RetryRestore -> retryRestore()
            TrailMakerAction.StartFreshAfterRestoreFailure -> startFreshAfterRestoreFailure()
            else -> exit.onAction(action)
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
        get() = isRestoring && !exit.state.isBusy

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
    fun onBackRequested(onBack: () -> Unit): Boolean = exit.onBackRequested(onBack)

    /** The screen has shown why a save or a close stopped; see [TrailMakerUiState.hasUnseenStop]. */
    fun onStopSeen() = exit.onStopSeen()

    /** The screen has gone where [TrailMakerUiState.savedHikeId] or [TrailMakerUiState.closeCompleted] sent it. */
    fun consumeNavigation() {
        exit.consumeNavigation()
    }

    /**
     * Trail Maker was asked for while other screens covered it. One that had finished meanwhile
     * opens again as a new one would: with the drawing kept for later, or an empty one. One that is
     * still drawing or saving goes on.
     */
    fun onReturnedTo() {
        if (!exit.consumeNavigation()) return
        drawingEnabled = false
        hasFramedDrawing = false
        // How the finished trail was made, its travel mode for one, goes with it.
        if (engine.isEmpty) engine.replace(StoredTrailDraft.Empty)
        drawing.resume()
        finishRestore(persistPendingDestination = true)
    }

    fun onCloseRequested() = exit.onCloseRequested()

    fun onDiscardTrail() = exit.onDiscardTrail()

    fun onKeepForLater() = exit.onKeepForLater()

    /** Try Again on a close failure: finishes the same way out the hiker already chose. */
    fun onRetryClose() = exit.onRetryClose()

    fun onConfirmSave() = exit.onConfirmSave()

    private fun observeSettingsAndRecents() {
        viewModelScope.launch {
            userSettingsRepository.userSettings
                .catch { error -> if (error !is IOException) throw error }
                .collect { settings ->
                    // A stop pin's height is spoken in the chosen units, so the overlay follows them.
                    val unitChanged = distanceUnit != settings.distanceUnit
                    distanceUnit = settings.distanceUnit
                    val coloringChanged = routeColoring != settings.routeColoring
                    savedRouteColoring = settings.routeColoring
                    routeColoring = settings.routeColoring
                    val foundChanged = foundController.onSettings(settings)
                    if (unitChanged || coloringChanged || foundChanged) {
                        publishAll()
                    } else {
                        publishUiState()
                    }
                }
        }
        foundController.observeSaves()
        stopSearchController.observeRecents()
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
        if (restoreFailure == null || isRestoring || exit.state.isClosing) return
        isRestoring = true
        restoreFailure = null
        startFreshFailed = false
        publishUiState()
        restoreInitialDraft()
    }

    private fun startFreshAfterRestoreFailure() {
        if (restoreFailure == null || isRestoring || exit.state.isClosing) return
        startFreshFailed = false
        exit.startFresh { isCleared ->
            if (isCleared) {
                restoreFailure = null
                isTemporaryStorage = false
                finishRestore(persistPendingDestination = true)
            } else {
                startFreshFailed = true
                publishUiState()
            }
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
        exit.forgetToldLegs()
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
        stopSearchController.open(target)
    }

    private fun onStopPicked(target: TrailStopSearchTarget, coordinate: GeoCoordinate) {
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
            is TrailDraftSelection.Photo -> foundController.photo(next.photoId)?.coordinate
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

    /** A photo that is no longer held closes its card, and the pins on the map follow the ones that are. */
    private fun onFoundPhotosChanged() {
        if (selection is TrailDraftSelection.Photo && selectedPhoto() == null) selection = null
        publishOverlay()
    }

    /**
     * *Add Stop* on a photo's card: a stop where the camera stood, put where the card said, and named
     * by its address as a dropped pin is, since a Commons file name is as often a camera's
     * `IMG_2041` as a place. The photo stays on the map, and is saved with the trail if the line
     * passes it.
     */
    private fun addStopFromPhoto(photoId: String) {
        val photo = foundController.photo(photoId) ?: return
        selection = null
        engine.addStop(
            coordinate = photo.coordinate,
            name = "",
            onLineWithinMeters = TrailDraftEngine.PLACE_ON_LINE_METERS
        )
        commitAddedStop()
    }

    /**
     * *Add Stop* on a found place's card: a stop named after the place, where its card said it would
     * go. A place beside a leg splits that leg, so on a loop one beside the way back goes in before
     * it. The place stays found: its pin hides under the stop, and comes back if the stop is removed.
     */
    private fun addStopFromFoundPlace(placeId: String) {
        val place = engine.foundPlaceShown(placeId, foundController.shownPlaceSymbols) ?: return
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
        exit.forgetToldLegs()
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
            is TrailDraftSelection.Photo -> foundController.photo(current.photoId)?.let {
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

    private fun clearDraftState() {
        drawing.clear()
        cancelRouting()
        cancelNaming()
        shadingController.reset()
        elevationController.reset()
        stopSearchController.close()
        droppedPin = null
        selection = null
        placeCardAddress = null
        followsPathsFromOfflineMaps = false
        foundController.reset()
        engine.clear()
        if (ownsDraftOverlay) {
            trailDraftOverlayState.clearOverlay()
            foundController.leaveMap()
        }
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
        exit.forgetToldLegs()
        persistDraft()
        resolveLegs(retryingRefusals = false)
        publishAll()
        enqueueUnnamedStops()
    }

    private fun persistDraft() {
        if (restoreFailure != null || isTemporaryStorage) return
        exit.storeDrawing()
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
        foundController.publish()
        publishUiState()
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
                photoPins = foundController.photoPins,
                shadedStretches = shadingController.activeStretches(
                    routeColoring = routeColoring,
                    elevationAvailable = routeElevationSource.isAvailable
                ),
                climb = elevationController.summary?.toRouteClimb()
            )
        )
    }

    private fun publishUiState() {
        val left = exit.state as? TrailDraftExitState.Left
        uiStateFlow.value = TrailMakerUiStateMapper.map(
            TrailMakerUiProjectionInput(
                drawing = drawingEnabled,
                engine = engine,
                drawnPlaceSymbols = foundController.shownPlaceSymbols,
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
                isDrawingUnstored = exit.isDrawingUnstored,
                isSaving = exit.state.isSaving,
                isClosing = exit.state.isClosing,
                closeFailure = exit.closeFailure,
                savedHikeId = left?.hikeId,
                closeCompleted = left != null && left.hikeId == null,
                hasUnseenStop = exit.hasUnseenStop,
                showCloseDialog = exit.showCloseDialog,
                showNameDialog = exit.showNameDialog,
                namingStartedAtEpochMillis = exit.namingStartedAtEpochMillis,
                refusal = exit.refusal,
                savePathWarning = exit.savePathWarning,
                droppedPin = droppedPin,
                selection = selection,
                placeCardAddress = placeCardAddress,
                pendingPlaceShare = pendingPlaceShare,
                showPlaceShareFailure = showPlaceShareFailure,
                currentMakerTip = currentMakerTip,
                followsPathsFromOfflineMaps = followsPathsFromOfflineMaps,
                places = foundController.uiState(),
                photoCard = selectedPhoto()?.let { photo ->
                    TrailPhotoCardInput(photo = photo, spot = foundController.spotOf(photo.id))
                }
            )
        )
    }

    private fun selectedPhoto(): CommonsTrailPhoto? =
        (selection as? TrailDraftSelection.Photo)?.let { foundController.photo(it.photoId) }

    private fun cancelShading() {
        shadingController.cancel()
        elevationController.cancel()
    }

    internal companion object {
        /** See [TrailDraftExit.PATHS_WAIT_LIMIT_MILLIS]. */
        const val PATHS_WAIT_LIMIT_MILLIS = TrailDraftExit.PATHS_WAIT_LIMIT_MILLIS
        private const val INITIAL_CLAIM_DEPTH = 1
        private const val PICKED_STOP_ZOOM = 14.0
    }
}
