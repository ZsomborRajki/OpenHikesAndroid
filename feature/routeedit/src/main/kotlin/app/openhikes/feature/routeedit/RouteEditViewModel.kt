package app.openhikes.feature.routeedit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteEditSources
import app.openhikes.core.model.RoutePath
import app.openhikes.core.model.RouteStep
import app.openhikes.core.model.RouteSteps
import app.openhikes.core.model.RouteStretchRouter
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.RouteTrimLine
import app.openhikes.core.model.RoutedStretchWay
import app.openhikes.core.model.replacementEndpoints
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import app.openhikes.core.ui.navigation.RouteEditRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Scoped ViewModel for [RouteEditRoute] owning off-main route measurement, handle drags,
 * stretch and whole-route steps, undo, atomic save/revert, and live map overlay publication.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel(assistedFactory = RouteEditViewModel.Factory::class)
class RouteEditViewModel @AssistedInject constructor(
    @Assisted rawHikeId: String,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val trailWalkController: TrailWalkController,
    private val routeStretchRouter: RouteStretchRouter,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val routeEditOverlayState: RouteEditOverlayState,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(rawHikeId: String): RouteEditViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)
    private val routeKey = RouteEditRoute(hikeId)
    private val session = RouteEditSession(hikeId)
    private var distanceUnit: DistanceUnit = DistanceUnit.METRIC
    private var hasAutoFitted: Boolean = false
    private var forkLookup: Job? = null
    private var stepBeingMade: Job? = null

    private val uiStateFlow = MutableStateFlow(RouteEditUiState(hikeId = hikeId))
    private val rangeStateFlow = MutableStateFlow(RouteTrimRangeState())

    val uiState: StateFlow<RouteEditUiState> = uiStateFlow.asStateFlow()
    val rangeState: StateFlow<RouteTrimRangeState> = rangeStateFlow.asStateFlow()

    private val feedback = InteractionHaptics()
    internal val haptics = feedback.changes

    private val mapInteractionHandler = object : RouteEditMapInteractionHandler {
        override fun onDragHandle(handle: RouteTrimHandle, towards: GeoCoordinate) {
            if (session.moveHandleTowards(handle, towards)) {
                publishRangeAndOverlay()
                publishCoarseState()
            }
        }

        override fun onAdjustHandle(handle: RouteTrimHandle, direction: Int) {
            adjustTrimHandle(handle, direction)
        }

        override fun onBeginPull(coordinate: GeoCoordinate, reachMeters: Double): Boolean {
            if (!ownsRouteOverlay) return false
            val started = session.beginPull(coordinate, reachMeters)
            if (started) {
                feedback.signal(InteractionHaptic.TARGET_HIT)
                publishOverlay()
            }
            return started
        }

        override fun onMovePull(coordinate: GeoCoordinate) {
            if (ownsRouteOverlay && session.movePull(coordinate)) publishOverlay()
        }

        override fun onEndPull(coordinate: GeoCoordinate, movedEnough: Boolean) {
            val pull = session.activePull
            if (!ownsRouteOverlay || pull == null || !movedEnough) {
                onCancelPull()
                return
            }
            reroutePull(pull, coordinate)
        }

        override fun onCancelPull() {
            if (session.cancelPull()) publishOverlay()
        }
    }

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                selectedHikeId = hikeId,
                hiddenRouteHikeId = hikeId
            )
        )
        routeEditOverlayState.bindHandler(hikeId, mapInteractionHandler)
        viewModelScope.launch {
            userSettingsRepository.userSettings
                .catch { error -> if (error !is IOException) throw error }
                .collect { settings ->
                    distanceUnit = settings.distanceUnit
                    publishCoarseState()
                }
        }
        loadInitial()
    }

    override fun onCleared() {
        routeEditOverlayState.clearIfHandler(mapInteractionHandler)
        // A reopened editor has the same route key, so its claim must survive this visit.
        if (routeEditOverlayState.boundHikeId != hikeId) mapClaimCoordinator.releaseClaim(routeKey)
    }

    fun onAction(action: RouteEditAction) {
        when (action) {
            is RouteEditAction.MoveHandle -> moveTrimHandle(action.isStart, action.meters)
            is RouteEditAction.AdjustHandle -> adjustTrimHandle(
                if (action.isStart) RouteTrimHandle.START else RouteTrimHandle.END,
                action.direction
            )
            RouteEditAction.RemoveCarriedStart -> applyCarriedOffer(RouteTrimHandle.START)
            RouteEditAction.RemoveCarriedEnd -> applyCarriedOffer(RouteTrimHandle.END)
            is RouteEditAction.FocusCheck -> focusCheck(action.checkId)
            is RouteEditAction.ChooseCheck -> chooseCheck(action.checkId, action.choice)
            RouteEditAction.RequestRevert -> updateDialogState(showRevert = true)
            RouteEditAction.DismissRevert -> updateDialogState(showRevert = false)
            RouteEditAction.DismissRefusal -> updateDialogState(clearRefusal = true)
            else -> onStepAction(action)
        }
    }

    private fun onStepAction(action: RouteEditAction) {
        when (action) {
            RouteEditAction.BeginStretch -> beginStretch()
            RouteEditAction.EndStretch -> endStretch()
            RouteEditAction.FollowTrails -> followTrailsAcrossStretch()
            RouteEditAction.StraightenStretch -> straightenStretch()
            RouteEditAction.RemoveStretch -> takeOutStretch()
            RouteEditAction.ReverseRoute -> makeWholeStep(RouteStep.Reverse)
            RouteEditAction.OutAndBack -> if (!uiStateFlow.value.keptEndsMeet) makeWholeStep(RouteStep.OutAndBack)
            RouteEditAction.CloseLoop -> closeLoop()
            RouteEditAction.StartLoopHere -> startLoopAtCut()
            RouteEditAction.UndoStep -> undoNewestChange()
            else -> Unit
        }
    }

    private fun moveTrimHandle(isStart: Boolean, meters: Double) {
        val handle = if (isStart) RouteTrimHandle.START else RouteTrimHandle.END
        if (session.moveHandle(handle, meters)) {
            publishRangeAndOverlay()
            publishCoarseState()
        }
    }

    private fun adjustTrimHandle(handle: RouteTrimHandle, direction: Int) {
        if (session.adjustHandle(handle, direction)) {
            feedback.signal(InteractionHaptic.TARGET_HIT)
            publishRangeAndOverlay()
            publishCoarseState()
        }
    }

    private fun updateDialogState(showRevert: Boolean? = null, clearRefusal: Boolean = false) {
        if (showRevert != null) session.showRevertDialog = showRevert
        if (clearRefusal) session.refusal = null
        publishCoarseState()
    }

    fun onSave() {
        if (session.isSaving || !session.canMakeSteps) return
        val input = session.captureSave() ?: return
        session.isSaving = true
        publishCoarseState()
        viewModelScope.launch {
            try {
                val loaded = input.sources
                val edited = withContext(defaultDispatcher) { input.buildEditedLine() } ?: return@launch
                val matchesOriginal = edited.route == loaded.saved &&
                    edited.steps.isEmpty() &&
                    edited.assembly?.isAsSaved != false
                val outcome = if (matchesOriginal && loaded.edit?.original != null) {
                    hikeRepository.revertRouteEdit(hikeId, expectedCurrentRoute = loaded.current)
                } else {
                    hikeRepository.applyRouteEdit(hikeId, expectedCurrentRoute = loaded.current, edited = edited)
                }
                handleSaveOutcome(outcome)
            } finally {
                endSaving()
            }
        }
    }

    fun onConfirmChecks(shownRevision: Int) {
        val loaded = session.sources
        val edit = loaded?.edit
        val canConfirm = loaded != null &&
            edit != null &&
            edit.isOwedALook &&
            !session.hasChanges &&
            !session.isSaving &&
            session.canMakeSteps &&
            session.sourcesRevision == shownRevision
        if (!canConfirm) return
        viewModelScope.launch {
            session.isSaving = true
            publishCoarseState()
            try {
                val outcome = hikeRepository.markRouteChecksLooked(
                    hikeId = hikeId,
                    expectedCurrentRoute = loaded.current,
                    expectedEdit = edit
                )
                handleSaveOutcome(outcome)
            } finally {
                endSaving()
            }
        }
    }

    fun onConfirmRevert() {
        session.showRevertDialog = false
        if (session.isSaving) return
        val loaded = session.sources ?: return
        viewModelScope.launch {
            session.isSaving = true
            publishCoarseState()
            try {
                val outcome = hikeRepository.revertRouteEdit(hikeId, expectedCurrentRoute = loaded.current)
                handleSaveOutcome(outcome)
            } finally {
                endSaving()
            }
        }
    }

    /**
     * Closing after a save is state for the screen to act on, and not a callback kept since the tap:
     * the activity may have been recreated meanwhile, with a back stack of its own. Until the screen
     * has closed ([consumeNavigation]) nothing is edited and Back waits, as during the write.
     */
    private fun endSaving() {
        session.isSaving = session.saveCompleted
        publishCoarseState()
    }

    /** The screen has closed as [RouteEditUiState.saveCompleted] asked. */
    fun consumeNavigation() {
        session.saveCompleted = false
        endSaving()
    }

    /**
     * A refusal because the hike's line is another one now starts the visit over on that line, so the
     * hiker is told over the line the next try is made on. Nothing of the old one is left to undo to.
     */
    private suspend fun handleSaveOutcome(outcome: RouteEditOutcome) {
        when (outcome) {
            is RouteEditOutcome.Refused -> {
                val reloadRefusal = if (outcome.refusal == RouteEditRefusal.LINE_CHANGED) loadLine() else null
                session.refusal = reloadRefusal ?: outcome.refusal
                publishCoarseState()
            }
            is RouteEditOutcome.Saved -> {
                trailWalkController.onHikeRouteChanged(hikeId, outcome.route)
                routeEditOverlayState.clearIfHandler(mapInteractionHandler)
                session.saveCompleted = true
            }
        }
    }

    private fun loadInitial() {
        viewModelScope.launch {
            val refusal = loadLine() ?: return@launch
            session.refusal = refusal
            publishCoarseState()
        }
    }

    /**
     * Starts the visit over on the hike's line as it is stored now, with the edit saved with it as the
     * only one made. Answers why it could not, leaving what is shown as it was, or `null` once it has.
     */
    private suspend fun loadLine(): RouteEditRefusal? {
        val hike = hikeRepository.observeHike(hikeId).first()
        val sources = hikeRepository.loadRouteEditSources(hikeId)
        return when {
            hike == null && !libraryStorage.isDurable() -> RouteEditRefusal.LIBRARY_UNAVAILABLE
            hike == null || sources == null || sources.current.size <= 1 -> RouteEditRefusal.LINE_CHANGED
            sources.isMissingOriginal || sources.isMissingTrace || sources.isUnreadable ->
                RouteEditRefusal.NOT_HERE_YET
            else -> {
                showLoaded(hike, sources)
                null
            }
        }
    }

    private suspend fun showLoaded(hike: Hike, sources: RouteEditSources) {
        val (measured, junctions, choiceMeters) = withContext(defaultDispatcher) {
            val line = RouteTrimLine.measure(
                sources = sources,
                assembly = sources.edit?.assembly,
                steps = sources.edit?.steps.orEmpty()
            )
            Triple(
                line,
                RouteEditSession.detectJunctionDistances(line),
                RouteEditSession.computeChoiceMeters(sources)
            )
        }
        // A refused revert can come here with a step still being made on the line this one replaces.
        stepBeingMade?.cancel()
        session.applyLoaded(hike, sources, measured, junctions, choiceMeters)
        lookUpForks()
        publishAll()
        if (!hasAutoFitted) {
            measured.profile.boundingBox?.let { bounds ->
                hasAutoFitted = true
                requestFitBounds(bounds)
            }
        }
    }

    private fun applyCarriedOffer(handle: RouteTrimHandle) {
        if (session.takeOffCarriedEnd(handle)) {
            publishRangeAndOverlay()
            publishCoarseState()
        }
    }

    private fun focusCheck(checkId: Int) {
        val bounds = session.focusCheck(checkId)
        publishCoarseState()
        publishOverlay()
        if (bounds != null) requestFitBounds(bounds)
    }

    private fun chooseCheck(checkId: Int, choice: RouteCheck.Choice) {
        val current = session.checks.firstOrNull { it.id == checkId }
        val canEdit = current != null && session.steps.isEmpty() && !session.isSelectingStretch && session.canMakeSteps
        if (!canEdit) return
        if (current.choice == choice) {
            focusCheck(checkId)
        } else {
            val loaded = session.sources
            val updatedChecks = session.checks.map { if (it.id == checkId) it.copy(choice = choice) else it }
            val updatedAssembly = session.assembly?.copy(checks = updatedChecks)
            if (loaded != null && updatedAssembly != null) {
                holdingSteps {
                    val (measured, junctions) = withContext(defaultDispatcher) {
                        val line = RouteTrimLine.measure(loaded, assembly = updatedAssembly, steps = session.steps)
                        line to RouteEditSession.detectJunctionDistances(line)
                    }
                    val bounds = session.applyChecksChanged(
                        nextChecks = updatedChecks,
                        measured = measured,
                        junctions = junctions,
                        focusedId = checkId
                    )
                    lookUpForks()
                    publishAll()
                    if (bounds != null) requestFitBounds(bounds)
                }
            }
        }
    }

    private fun requestFitBounds(bounds: GeoBoundingBox) {
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = bounds
            )
        )
    }

    private fun beginStretch() {
        if (session.line == null || !session.canMakeSteps || session.isSelectingStretch) return
        holdingSteps {
            val cut = session.trimRange
            val nextSteps = if (cut != null) {
                session.steps + RouteStep.Trim(cut.start, cut.endInclusive, session.pausesTakenOff.rawValue)
            } else {
                session.steps
            }
            redrawWith(nextSteps, selectingStretch = true, onlyForStretch = cut != null)
        }
    }

    private fun endStretch() {
        if (!session.isSelectingStretch || session.isSaving) return
        holdingSteps {
            val last = session.steps.lastOrNull()
            if (session.trimStepIsOnlyForTheStretch && last is RouteStep.Trim) {
                val cuts = EditedLine.Cuts(
                    range = last.startMeters..last.endMeters,
                    takingOff = RouteTrim.EndPauses(last.endPauses)
                )
                redrawWith(session.steps.dropLast(1), cuts = cuts)
            } else {
                redrawWith(session.steps)
            }
        }
    }

    private fun straightenStretch() {
        if (!session.isSelectingStretch || !session.canMakeSteps) return
        holdingSteps {
            applyNewStep(RouteStep.Replace(session.startMeters, session.endMeters, RoutePath.STRAIGHT))
        }
    }

    private fun takeOutStretch() {
        if (!session.isSelectingStretch || !session.canMakeSteps || uiStateFlow.value.picksWholeLine) return
        holdingSteps {
            applyNewStep(RouteStep.Pause(session.startMeters, session.endMeters))
        }
    }

    private fun followTrailsAcrossStretch() {
        val canFollow = routeStretchRouter.supportsMappedRouting && session.isSelectingStretch && session.canMakeSteps
        if (!canFollow) return
        holdingSteps {
            val line = session.line ?: return@holdingSteps
            val asked = session.stepGround
            val endpoints = withContext(defaultDispatcher) {
                line.replacementEndpoints(asked.startMeters, asked.endMeters)
            }
            if (endpoints == null || session.stepGround != asked) return@holdingSteps
            val way = lookUpWay(endpoints.first, endpoints.second)
            if (way == null || session.stepGround != asked) return@holdingSteps
            if (!way.isMapped) {
                session.refusal = RouteEditRefusal.NO_MAPPED_WAY
                publishCoarseState()
                return@holdingSteps
            }
            val path = RoutePath.fromCoordinates(way.coordinates)
            applyNewStep(RouteStep.Replace(asked.startMeters, asked.endMeters, path), expectedGround = asked)
        }
    }

    private fun makeWholeStep(step: RouteStep) {
        if (!session.canMakeSteps || session.isSelectingStretch) return
        holdingSteps { applyNewStep(step) }
    }

    private fun closeLoop() {
        val from = session.spotOf(RouteTrimHandle.END)
        val to = session.spotOf(RouteTrimHandle.START)
        val canClose = session.canMakeSteps && !session.isSelectingStretch && !uiStateFlow.value.keptEndsMeet
        if (!canClose || from == null || to == null) return
        holdingSteps {
            val asked = session.stepGround
            val way = lookUpWay(from, to)
            val mappedWay = way?.takeIf { it.isMapped }
            val path = mappedWay?.let { RoutePath.fromCoordinates(it.coordinates) } ?: RoutePath.STRAIGHT
            applyNewStep(
                RouteStep.CloseLoop(path),
                expectedGround = asked,
                unmapped = RouteEditSession.UnmappedConnector.CLOSE_LOOP.takeIf { mappedWay == null }
            )
        }
    }

    private fun startLoopAtCut() {
        if (!uiStateFlow.value.canStartLoopAtCut || !session.canMakeSteps) return
        holdingSteps {
            redrawWith(session.steps + RouteStep.StartAt(session.startMeters), isNewStep = true)
        }
    }

    /** Takes back the newest change: what the handles cut, which is newer than any step, or else the last step. */
    private fun undoNewestChange() {
        if (!session.canUndo) return
        if (session.isTrimmed) {
            session.clearCuts()
            publishAll()
            return
        }
        holdingSteps {
            val (nextSteps, cuts) = session.buildUndoTarget()
            redrawWith(nextSteps, cuts = cuts)
        }
    }

    private fun reroutePull(pull: RouteEditSession.PullState, via: GeoCoordinate) {
        val currentLine = session.line
        val canReroute = session.canMakeSteps && !session.isSelectingStretch && pull.ground == session.stepGround
        val isValidContext = currentLine != null && canReroute
        val from = if (isValidContext) pull.coverCoordinates.firstOrNull() else null
        val to = if (isValidContext) pull.coverCoordinates.lastOrNull() else null
        if (from == null || to == null) {
            if (session.cancelPull()) publishOverlay()
            return
        }
        val begins = if (session.cuts(RouteTrimHandle.START)) session.startMeters else 0.0
        val startOnKept = pull.stretchStartMeters - begins
        val endOnKept = pull.stretchEndMeters - begins
        holdingSteps {
            val way = lookUpWay(from, to, through = via)
            val routed = way?.takeIf { it.coordinates.isNotEmpty() }
            val coords = routed?.coordinates ?: listOf(via)
            val landed = applyNewStep(
                RouteStep.Replace(startOnKept, endOnKept, RoutePath.fromCoordinates(coords)),
                expectedGround = pull.ground,
                unmapped = RouteEditSession.UnmappedConnector.PULL.takeUnless { routed?.isMapped == true }
            )
            if (!landed && session.cancelPull()) {
                publishOverlay()
            }
        }
    }

    /** Asks for the mapped way a step takes, showing that it is being looked for until the answer comes. */
    private suspend fun lookUpWay(
        from: GeoCoordinate,
        to: GeoCoordinate,
        through: GeoCoordinate? = null
    ): RoutedStretchWay? {
        session.isRouting = true
        publishCoarseState()
        val way = routeStretchRouter.routeWay(from, to, through)
        currentCoroutineContext().ensureActive()
        session.isRouting = false
        publishCoarseState()
        return way
    }

    /**
     * Makes one step at a time. One that is cancelled lost the line it was made on, and [showLoaded]
     * has cleared its flags for the new one: it leaves them alone, since a later step may hold them.
     */
    private fun holdingSteps(block: suspend () -> Unit) {
        if (session.isMakingStep) return
        stepBeingMade = viewModelScope.launch {
            session.isMakingStep = true
            publishCoarseState()
            try {
                block()
            } finally {
                if (isActive) {
                    session.isMakingStep = false
                    publishCoarseState()
                }
            }
        }
    }

    /**
     * Makes [step] on the line. [unmapped] marks a step drawn straight where no mapped way was found,
     * which the sheet names until the step is undone so a straight connector is never saved unseen.
     */
    private suspend fun applyNewStep(
        step: RouteStep,
        expectedGround: RouteEditSession.StepGround? = null,
        unmapped: RouteEditSession.UnmappedConnector? = null
    ): Boolean {
        val canApply = session.line != null &&
            !session.isSaving &&
            (expectedGround == null || expectedGround == session.stepGround)
        if (!canApply) return false
        val next = session.buildStepListWithPendingTrim(step)
        return if (RouteSteps.pathCoordinateCount(next) > RouteSteps.MAXIMUM_PATH_COORDINATES) {
            session.refusal = RouteEditRefusal.TOO_MUCH_TO_KEEP
            publishCoarseState()
            false
        } else {
            redrawWith(next, isNewStep = true, unmapped = unmapped)
        }
    }

    private suspend fun redrawWith(
        nextSteps: List<RouteStep>,
        cuts: EditedLine.Cuts = EditedLine.Cuts(),
        selectingStretch: Boolean = false,
        onlyForStretch: Boolean = false,
        isNewStep: Boolean = false,
        unmapped: RouteEditSession.UnmappedConnector? = null
    ): Boolean {
        val loaded = session.sources
        val before = session.line
        if (loaded == null || before == null) return false
        val (after, junctions) = withContext(defaultDispatcher) {
            val measured = RouteTrimLine.measure(loaded, assembly = session.assembly, steps = nextSteps)
            measured to RouteEditSession.detectJunctionDistances(measured)
        }
        val noOpNewStep = isNewStep && !after.lastStepChangedLine
        val sameRoute = after.route == before.route &&
            nextSteps.size >= session.steps.size &&
            selectingStretch == session.isSelectingStretch
        val unchanged = noOpNewStep || sameRoute
        if (!unchanged) {
            session.applyRedrawn(
                nextSteps = nextSteps,
                measured = after,
                junctions = junctions,
                cuts = cuts,
                selectingStretch = selectingStretch,
                onlyForStretch = onlyForStretch,
                unmappedLastStep = unmapped
            )
            lookUpForks()
            publishAll()
        }
        return !unchanged
    }

    /**
     * Reads the trail forks the line now shown passes, off the main thread, for the pulls made on it.
     * A pull grabbed before they arrive is bounded as without them. An answer for a line since undone,
     * remeasured, or left is dropped: the lookup is cancelled with it, and checked against the line.
     */
    private fun lookUpForks() {
        val profile = session.line?.profile ?: return
        val revision = session.lineRevision
        forkLookup?.cancel()
        forkLookup = viewModelScope.launch {
            val forks = routeStretchRouter.forksAlong(profile)
            session.applyForks(revision, forks)
        }
    }

    private fun publishAll() {
        publishCoarseState()
        publishRangeAndOverlay()
    }

    private fun publishCoarseState() {
        uiStateFlow.value = session.snapshotUiState(
            distanceUnit = distanceUnit,
            canFollowTrails = routeStretchRouter.supportsMappedRouting
        )
    }

    private fun publishRangeAndOverlay() {
        rangeStateFlow.value = session.snapshotRangeState()
        publishOverlay()
    }

    private val ownsRouteOverlay: Boolean
        get() = routeEditOverlayState.interactionHandler === mapInteractionHandler

    private fun publishOverlay() {
        // A detached gesture still cancels its own pull, even after another editor took the map.
        if (!ownsRouteOverlay) return
        session.buildMapOverlay()?.let { routeEditOverlayState.show(it) }
    }

    private companion object {
        const val INITIAL_CLAIM_DEPTH = 2
    }
}
