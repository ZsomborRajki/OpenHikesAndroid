package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingScreenSeen
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.settleLaunchRecovery
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.OrderedHikePhotos
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.hapticsOnChange
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.permission.PreciseLocationRequests
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel for [RecordingRoute] owning coarse recording chrome, stop/discard dialog flows,
 * map-claim camera tracking, and delegation into [RecordingController].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel
class RecordingViewModel @Inject constructor(
    private val recordingController: RecordingController,
    private val recordingEntryCoordinator: RecordingEntryCoordinator,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    private val photoCaptureController: PhotoCaptureController,
    private val addPlaceRequestRelay: AddPlaceRequestRelay,
    private val launchConfigHolder: LaunchConfigHolder,
    private val photoPinWords: PhotoPinWords,
    private val appReviewPrompt: AppReviewPrompt,
    private val motionSensorAccess: MotionSensorAccess,
    savedState: SavedStateHandle,
    mapFocusGate: MapFocusGate = MapFocusGate(),
    private val screenSeen: RecordingScreenSeen = RecordingScreenSeen {}
) : ViewModel() {
    private val dialogState = MutableStateFlow(RecordingDialogState())

    /** Typing in the stop dialog does not rebuild the recording screen. */
    private val stopName = MutableStateFlow("")
    internal val stopNameDraft: StateFlow<String> = stopName.asStateFlow()
    private val keptActions = KeptRecordingActions(recordingController, hikeRepository, viewModelScope)
    private val pendingOpenPlaceIdState = MutableStateFlow<String?>(null)
    internal val pinHaptics = pendingOpenPlaceIdState.hapticsOnChange(InteractionHaptic.TARGET_HIT)
    private val pendingOpenPhotoIdState = MutableStateFlow<String?>(null)

    /** The 12/24-hour clock the photo pins announce their times on, as the route last saw it. */
    private val clockPreferenceState = MutableStateFlow(photoPinWords.is24HourClock())
    private var pendingSaveSessionId: String? = null

    /** The session whose save the hiker's Save in the name question began, until it asks once. */
    private var namedSaveSessionId: String? = null

    /** The failed Stop being done again. A second one beside it would fail, and give up on the first one's save. */
    private var stoppingAgain: Job? = null

    /** The start, or the resume of one recording, that waits for Android's answer about location. */
    internal val locationRequests = PreciseLocationRequests(savedState) {
        mapFocusGate.claim(underWay = null).let { token -> { mapFocusGate.holds(token, underWay = null) } }
    }

    /** The seed a start waiting on the location permission answer begins with. */
    private var pendingStartSeed: RecordingSeed? = null

    private val placesInteractionHandler = object : TrailPlacesMapInteractionHandler {
        override fun onTapPlacePin(placeId: String) {
            pendingOpenPlaceIdState.value = placeId
        }
    }

    private val photosInteractionHandler = object : TrailPhotosMapInteractionHandler {
        override fun onTapPhotoPin(pinId: String) {
            trailPhotosOverlayState.togglePin(RecordingRoute, pinId)
        }

        override fun onTapPhotoCallout(photoId: String) {
            trailPhotosOverlayState.closeCallout(RecordingRoute)
            pendingOpenPhotoIdState.value = photoId
        }

        override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? =
            hikeRepository.readPhotoThumbnailBytes(photo)
    }

    private val activeDraftFlow = recordingController.state
        .map { session -> session.sessionId?.takeIf { session.isActive } }
        .distinctUntilChanged()
        .flatMapLatest { sessionId ->
            if (sessionId == null) {
                flowOf(DraftKeepsakes())
            } else {
                hikeRepository.observeHike(HikeId(sessionId)).map { hike ->
                    if (hike == null) {
                        DraftKeepsakes()
                    } else {
                        DraftKeepsakes(
                            places = hike.places,
                            photos = OrderedHikePhotos.from(hike.photos).photos,
                            tintHex = hike.tintHex
                        )
                    }
                }
            }
        }

    val stats: StateFlow<RecordingStatsSnapshot> = recordingController.stats

    val uiState: StateFlow<RecordingUiState> = combine(
        recordingController.state,
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) emit(UserSettings()) else throw exception
        },
        launchConfigHolder.current,
        combine(dialogState, keptActions.state, locationRequests.request, ::Triple),
        combine(
            activeDraftFlow,
            pendingOpenPlaceIdState,
            pendingOpenPhotoIdState,
            firstRunTipsRepository.state,
            motionSensorAccess.isGranted
        ) { draft, openPlace, openPhoto, tipsState, motionAccessGranted ->
            RecordingExtrasBundle(
                draft = draft,
                pendingOpenPlaceId = openPlace,
                pendingOpenPhotoId = openPhoto,
                isAddPlaceTipDue = tipsState.currentRecordingTip == FirstRunTip.ADD_PLACE,
                motionAccessGranted = motionAccessGranted
            )
        }
    ) { session, settings, launchConfig, (dialog, keptCard, locationRequest), extras ->
        val askedHere = dialog.askedStopSessionId == session.sessionId
        RecordingUiState(
            session = session,
            distanceUnit = settings.distanceUnit,
            isSimulatedLocationEnabled = launchConfig.enableSimulatedLocation,
            stopDialogStep = dialog.stopDialogStep.takeIf { askedHere && session.isStoppable },
            offeredTitle = dialog.offeredTitle,
            showDiscardDialog = askedHere && dialog.showDiscardDialog,
            savedHikeId = dialog.savedHikeId,
            discardCompleted = dialog.discardCompleted,
            discardedHikeId = dialog.discardedHikeId,
            offerMotionAccess = session.phase == RecordingPhase.RECORDING &&
                settings.autoPauseEnabled &&
                !settings.motionAccessAsked &&
                motionSensorAccess.isSupported &&
                !extras.motionAccessGranted &&
                locationRequest == null &&
                !launchConfig.isUiTesting,
            showMotionAccessDisclosure = dialog.showMotionAccessDisclosure,
            requestMotionAccess = dialog.requestMotionAccess,
            places = extras.draft.places,
            pendingOpenPlaceId = extras.pendingOpenPlaceId,
            photos = extras.draft.photos,
            pendingOpenPhotoId = extras.pendingOpenPhotoId,
            showAddPlaceTip = session.offersAddPlace() && extras.isAddPlaceTipDue,
            keptCard = keptCard
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = RecordingUiState(
            session = recordingController.state.value,
            isSimulatedLocationEnabled = launchConfigHolder.current.value.enableSimulatedLocation,
            showAddPlaceTip = recordingController.state.value.offersAddPlace() &&
                firstRunTipsRepository.state.value.currentRecordingTip == FirstRunTip.ADD_PLACE
        )
    )

    init {
        val initialState = recordingController.state.value
        if (initialState.phase == RecordingPhase.SAVING && initialState.sessionId != null) {
            pendingSaveSessionId = initialState.sessionId
        }
        mapClaimCoordinator.registerClaim(MapClaim(routeKey = RecordingRoute, depth = DEFAULT_CLAIM_DEPTH))
        observeLiveCameraTracking()
        observeCompletedSaves()
        observeRecordingKeepsakes()
        observePhotoCaptureSubject()
        observeStopRequests()
    }

    /**
     * Only the resumed entry takes a Start. A popped screen can keep its ViewModel until its exit
     * animation finishes, while the next screen already waits for the same location question.
     */
    internal fun takeStartsWhileResumed() = viewModelScope.launch {
        recordingEntryCoordinator.pendingAutoStart.collect { requested ->
            if (requested) {
                val settled = recordingController.state.first { it.phase != RecordingPhase.RECOVERING }
                val request = recordingEntryCoordinator.consumeAutoStartRequest()
                if (request != null && settled.canBeginRecording()) dispatchStart(request.seed, isHandedOver = true)
            }
        }
    }

    private fun observeStopRequests() {
        viewModelScope.launch {
            recordingEntryCoordinator.pendingStopPrompt.collect { sessionId ->
                if (sessionId == null) return@collect
                settleLaunchRecovery()
                if (recordingEntryCoordinator.consumeStopPrompt(sessionId)) {
                    handleStopRequested(endsEmptyRecording = false, expectedSessionId = sessionId)
                }
            }
        }
        viewModelScope.launch {
            recordingEntryCoordinator.pendingStopQuestion.collect { requested ->
                if (requested) settleLaunchRecovery()
                if (requested && recordingEntryCoordinator.consumeStopQuestion()) {
                    handleStopRequested(endsEmptyRecording = false)
                }
            }
        }
    }

    private suspend fun settleLaunchRecovery() {
        recordingController.settleLaunchRecovery(launchConfigHolder.current.value.disableAutomaticRecovery)
    }

    override fun onCleared() {
        // Leaving the screen where a failed *Record Instead* was explained gives up its retry: a
        // Start on a later visit is a recording of its own, never one clocked from that walk.
        recordingController.letGoOfUnclaimedWalk()
        trailPlacesOverlayState.clearClaim(RecordingRoute)
        trailPhotosOverlayState.clearClaim(RecordingRoute)
        photoCaptureController.releaseSubject(RecordingRoute)
        mapClaimCoordinator.releaseClaim(RecordingRoute)
    }

    /** The screen has been in front with [shown] on it for long enough to be read. */
    fun onScreenSeen(shown: RecordingSessionState) = screenSeen.onRecordingScreenSeen(shown)

    /** The route's report of the reader's 12/24-hour clock, so the photo pins announce times on it. */
    fun onClockPreferenceChanged(is24Hour: Boolean) {
        clockPreferenceState.value = is24Hour
    }

    fun consumePendingOpenPlace() {
        pendingOpenPlaceIdState.value = null
    }

    fun consumePendingOpenPhoto() {
        pendingOpenPhotoIdState.value = null
    }

    suspend fun loadPhotoThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    fun currentElapsedSeconds(): Double = recordingController.elapsedSeconds()

    /** The kept hike's GPX file went to the share sheet ([opened]), or nothing could take it. */
    fun onKeptShareOpened(opened: Boolean) = keptActions.onShareSheetOpened(opened)

    fun consumeNavigation() {
        dialogState.update { it.copy(savedHikeId = null, discardCompleted = false, discardedHikeId = null) }
    }

    @Suppress("CyclomaticComplexMethod")
    fun onAction(action: RecordingAction) {
        when (action) {
            // The screen's Start is where a failed *Record Instead* was explained, so it is the retry;
            // tapped while one still waits for the answer about location, it starts with the same seed.
            RecordingAction.Start -> if (recordingController.state.value.canBeginRecording()) {
                dispatchStart(recordingController.unclaimedSeed ?: pendingStartSeed)
            }
            is RecordingAction.PermissionResult -> handlePermissionResult(action.grantedFine)
            RecordingAction.Pause -> {
                val sessionId = recordingController.state.value.sessionId
                viewModelScope.launch { recordingController.pause(sessionId) }
            }
            RecordingAction.Resume -> recordingController.state.value.sessionId?.let(::dispatchResume)
            RecordingAction.Stop -> handleStopRequested()
            is RecordingAction.StopNameChanged -> stopName.value = action.value
            RecordingAction.ConfirmStopSave -> confirmStopSave()
            RecordingAction.ConfirmStopDiscard -> handleStopDiscardRequested()
            RecordingAction.DismissStopDialog -> dialogState.update {
                it.copy(stopDialogStep = null, askedStopSessionId = null)
            }
            RecordingAction.RequestDiscard -> {
                val sessionId = recordingController.state.value.sessionId
                if (sessionId != null) {
                    dialogState.update {
                        it.copy(stopDialogStep = null, showDiscardDialog = true, askedStopSessionId = sessionId)
                    }
                }
            }
            RecordingAction.ConfirmDiscard -> confirmDiscard()
            RecordingAction.DismissDiscardDialog -> dialogState.update {
                it.copy(showDiscardDialog = false, askedStopSessionId = null)
            }
            RecordingAction.RetrySave -> retrySave()
            RecordingAction.TryAgain -> tryAgain()
            is RecordingAction.FailureSeen -> onScreenSeen(action.session)
            RecordingAction.DismissFailure -> recordingController.dismissFailure()
            RecordingAction.DismissRecoveryNotice -> recordingController.dismissRecoveryNotice()
            RecordingAction.DismissAddPlaceTip -> firstRunTipsRepository.dismiss(FirstRunTip.ADD_PLACE)
            RecordingAction.TakePhoto -> photoCaptureController.requestCamera()
            RecordingAction.AddPhotosFromLibrary -> photoCaptureController.requestLibrary()
            RecordingAction.AddPlace -> addPlaceRequestRelay.requestAddPlace()
            RecordingAction.OpenMotionAccess -> dialogState.update { it.copy(showMotionAccessDisclosure = true) }
            RecordingAction.MotionAccessContinue -> answerMotionAccess(requestPrompt = true)
            RecordingAction.MotionAccessNotNow -> answerMotionAccess(requestPrompt = false)
            RecordingAction.DismissMotionAccess -> dialogState.update { it.copy(showMotionAccessDisclosure = false) }
            RecordingAction.MotionAccessPromptShown -> dialogState.update { it.copy(requestMotionAccess = false) }
            RecordingAction.MotionAccessAnswered -> motionSensorAccess.refresh()
            RecordingAction.ShareKeptRecording -> keptActions.share()
            RecordingAction.RequestDiscardKeptRecording -> keptActions.requestDiscard()
            RecordingAction.ConfirmDiscardKeptRecording -> keptActions.confirmDiscard()
            RecordingAction.DismissDiscardKeptRecording -> keptActions.dismissDiscard()
            RecordingAction.TryAgainKeptRecording -> keptActions.tryAgain()
        }
    }

    private fun observeLiveCameraTracking() {
        viewModelScope.launch {
            recordingController.trace
                .map { it.lastCoordinate }
                .distinctUntilChanged()
                .filterNotNull()
                .collect { coordinate ->
                    mapClaimCoordinator.requestCameraCommand(
                        routeKey = RecordingRoute,
                        command = MapCameraCommand.MoveTo(
                            id = mapClaimCoordinator.nextCommandId(),
                            center = coordinate,
                            zoom = FOLLOW_ZOOM,
                            followsHiker = true
                        )
                    )
                }
        }
    }

    private fun observeCompletedSaves() {
        viewModelScope.launch {
            recordingController.state.collect { session ->
                if (session.phase == RecordingPhase.SAVING && session.sessionId != null) {
                    pendingSaveSessionId = session.sessionId
                }
            }
        }
        viewModelScope.launch {
            recordingController.completedSave
                .filterNotNull()
                .collect { completed ->
                    if (pendingSaveSessionId == completed.sessionId) {
                        pendingSaveSessionId = null
                        askForRatingIfNamed(completed.sessionId)
                        recordingController.consumeCompletedSave(completed.hikeId)
                        dialogState.update { it.copy(savedHikeId = completed.hikeId) }
                    }
                }
        }
    }

    private fun observeRecordingKeepsakes() {
        viewModelScope.launch {
            combine(activeDraftFlow, clockPreferenceState, ::Pair).collect { (draft, is24Hour) ->
                val placePins = draft.places.map { place ->
                    MapPlacePin(
                        id = place.id,
                        coordinate = place.coordinate,
                        symbol = place.symbolKind,
                        name = place.name
                    )
                }
                trailPlacesOverlayState.setClaim(
                    TrailPlacesClaim(
                        routeKey = RecordingRoute,
                        overlay = MapTrailPlacesOverlay(pins = placePins),
                        handler = placesInteractionHandler
                    )
                )
                trailPhotosOverlayState.setHikePhotos(
                    routeKey = RecordingRoute,
                    photos = draft.photos,
                    tintHex = draft.tintHex,
                    words = photoPinWords,
                    is24Hour = is24Hour,
                    handler = photosInteractionHandler
                )
            }
        }
    }

    private fun observePhotoCaptureSubject() {
        viewModelScope.launch {
            recordingController.state
                // A recording on a launch that could not open the library has no hike to take one.
                .map { session ->
                    session.sessionId?.takeIf { session.isActive && !session.libraryUnavailable }?.let(::HikeId)
                }
                .distinctUntilChanged()
                .collect { activeHikeId ->
                    if (activeHikeId == null) {
                        photoCaptureController.releaseSubject(RecordingRoute)
                    } else {
                        photoCaptureController.registerSubject(
                            PhotoCaptureSubject(
                                routeKey = RecordingRoute,
                                depth = DEFAULT_CLAIM_DEPTH,
                                hikeId = activeHikeId,
                                placeId = null,
                                anchorProvider = { shutterMillis ->
                                    recordingController.photoCoordinateAt(shutterMillis)
                                }
                            )
                        )
                    }
                }
        }
    }

    /** [isHandedOver] for the tap that opened this screen to start the recording. */
    private fun dispatchStart(carrying: RecordingSeed?, isHandedOver: Boolean = false) {
        if (launchConfigHolder.current.value.enableSimulatedLocation) {
            pendingStartSeed = null
            viewModelScope.launch { recordingController.start(carrying) }
        } else {
            pendingStartSeed = carrying
            locationRequests.ask(START_ACTION, isHandedOver)
        }
    }

    /** As a start does, a resume asks for location where it is missing: Android may have taken it back meanwhile. */
    private fun dispatchResume(sessionId: String) {
        if (launchConfigHolder.current.value.enableSimulatedLocation) {
            viewModelScope.launch { recordingController.resume(sessionId) }
        } else {
            locationRequests.ask(RESUME_ACTION_PREFIX + sessionId)
        }
    }

    private fun handlePermissionResult(grantedFine: Boolean) {
        val answered = locationRequests.takeAnswered() ?: return
        if (answered != START_ACTION) {
            resumeAnswered(sessionId = answered.removePrefix(RESUME_ACTION_PREFIX))
            return
        }
        val carrying = pendingStartSeed
        pendingStartSeed = null
        viewModelScope.launch { recordingController.onPermissionResult(grantedFine, carrying) }
    }

    /**
     * Goes on with the recording the question was asked for, and with no other. After a refusal too:
     * the recorder looks at the access itself, leaves the recording paused and says what is missing.
     * An answer that outlived the process can be here before the recording it is about.
     */
    private fun resumeAnswered(sessionId: String) {
        viewModelScope.launch {
            settleLaunchRecovery()
            recordingController.resume(sessionId)
        }
    }

    /**
     * Only the screen's own Stop can end an empty recording. A link or delayed tile prompt
     * can ask the current question, even if the recording has grown a line since the tap.
     */
    private fun handleStopRequested(
        endsEmptyRecording: Boolean = true,
        expectedSessionId: String? = recordingController.state.value.sessionId
    ) {
        if (expectedSessionId == null) return
        viewModelScope.launch {
            val decision = recordingController.settledStopDecision(expectedSessionId) ?: return@launch
            when (decision.step) {
                RecordingStopStep.END_EMPTY -> if (endsEmptyRecording) handleEmptyStopDecision(decision.sessionId)
                RecordingStopStep.CONFIRM_DISCARD -> showConfirmDiscardDialog(decision.sessionId)
                RecordingStopStep.ASK_NAME -> showAskNameDialog(decision.sessionId, decision.typedName)
            }
        }
    }

    private suspend fun handleEmptyStopDecision(sessionId: String) {
        when (val result = recordingController.discardSessionIfEmpty(sessionId)) {
            EmptySessionDiscardResult.Discarded -> dialogState.update {
                it.copy(
                    stopDialogStep = null,
                    askedStopSessionId = null,
                    discardCompleted = true,
                    discardedHikeId = HikeId(sessionId)
                )
            }
            is EmptySessionDiscardResult.NotEmpty -> when (result.currentStep) {
                RecordingStopStep.ASK_NAME -> showAskNameDialog(sessionId)
                RecordingStopStep.CONFIRM_DISCARD -> showConfirmDiscardDialog(sessionId)
                RecordingStopStep.END_EMPTY -> Unit
            }
            EmptySessionDiscardResult.StaleOrBusy,
            EmptySessionDiscardResult.CleanupFailed -> Unit
        }
    }

    private fun showConfirmDiscardDialog(sessionId: String) {
        if (recordingController.state.value.sessionId == sessionId) {
            dialogState.update {
                it.copy(
                    showDiscardDialog = false,
                    stopDialogStep = RecordingStopStep.CONFIRM_DISCARD,
                    askedStopSessionId = sessionId
                )
            }
        }
    }

    /** Holds [typedName], given at an earlier Stop that could not be written, rather than the offered one. */
    private suspend fun showAskNameDialog(sessionId: String, typedName: String? = null) {
        val title = recordingController.suggestedTitleForSession(sessionId) ?: return
        if (recordingController.state.value.sessionId == sessionId) {
            stopName.value = typedName ?: title
            dialogState.update {
                it.copy(
                    showDiscardDialog = false,
                    stopDialogStep = RecordingStopStep.ASK_NAME,
                    offeredTitle = title,
                    askedStopSessionId = sessionId
                )
            }
        }
    }

    private fun handleStopDiscardRequested() {
        if (dialogState.value.stopDialogStep == RecordingStopStep.ASK_NAME) {
            dialogState.update { it.copy(stopDialogStep = null, showDiscardDialog = true) }
        } else {
            confirmDiscard()
        }
    }

    /**
     * Saves under the name the question holds. A save that went through has just been named, one
     * of the moments the store's rating prompt follows, whatever put the question up: the screen's
     * own Stop, the tile's prompt, or an exported link's ask-stop. It is the hiker's Save here that
     * asks, never the request that raised the question. A failed save never asks, and nor does its
     * *Retry Save* ([retrySave]) or *Try again* ([tryAgain]).
     *
     * The ask goes out when the controller publishes the completed save, before this screen hands
     * over to the saved hike's: that hand-over clears this ViewModel, and with it a `stop` still
     * on its way back to the main thread, which on a busy phone can lose the race. The answer of
     * `stop` asks too, for a completed save this screen did not see; either asks once.
     */
    private fun confirmStopSave() {
        val current = dialogState.value
        val expectedSessionId = current.askedStopSessionId
        dialogState.update { it.copy(stopDialogStep = null, askedStopSessionId = null) }
        if (expectedSessionId == null || expectedSessionId != recordingController.state.value.sessionId) return
        namedSaveSessionId = expectedSessionId
        val name = stopName.value
        save(expectedSessionId) {
            recordingController.stop(
                customName = name,
                offeredTitle = current.offeredTitle,
                expectedSessionId = expectedSessionId
            )
        }
    }

    private fun save(expectedSessionId: String, stop: suspend () -> Result<Hike>): Job {
        pendingSaveSessionId = expectedSessionId
        return viewModelScope.launch {
            stop().onSuccess {
                askForRatingIfNamed(expectedSessionId)
            }.onFailure {
                if (namedSaveSessionId == expectedSessionId) namedSaveSessionId = null
                val state = recordingController.state.value
                val stillSavingSame = state.sessionId == expectedSessionId &&
                    (state.canRetrySave || state.phase == RecordingPhase.SAVING)
                if (!stillSavingSame && pendingSaveSessionId == expectedSessionId) {
                    pendingSaveSessionId = null
                }
            }
        }
    }

    private fun askForRatingIfNamed(sessionId: String) {
        if (namedSaveSessionId != sessionId) return
        namedSaveSessionId = null
        appReviewPrompt.ask(AppReviewMoment.RECORDING_NAMED)
    }

    private fun confirmDiscard() {
        val current = dialogState.value
        val expectedSessionId = current.askedStopSessionId
        dialogState.update { it.copy(stopDialogStep = null, showDiscardDialog = false, askedStopSessionId = null) }
        if (expectedSessionId == null || expectedSessionId != recordingController.state.value.sessionId) return
        discardSession(expectedSessionId)
    }

    private fun discardSession(expectedSessionId: String) {
        if (pendingSaveSessionId == expectedSessionId) {
            pendingSaveSessionId = null
        }
        viewModelScope.launch {
            if (recordingController.discardSession(expectedSessionId)) {
                dialogState.update {
                    it.copy(discardCompleted = true, discardedHikeId = HikeId(expectedSessionId))
                }
            }
        }
    }

    /** Does again what failed, once for two quick taps: the second must not resume what the first one stops. */
    private fun tryAgain() {
        val current = recordingController.state.value
        val failure = current.failure ?: return
        val sessionId = current.sessionId
        when {
            sessionId == null -> {
                recordingController.dismissFailure()
                dispatchStart(recordingController.unclaimedSeed)
            }
            // The hiker already confirmed this discard; finish it rather than resume the recording.
            failure is RecordingFailure.Discard -> discardSession(sessionId)
            // Theirs or the tile's or the watch's: the hike was over, so finish that.
            (failure as? RecordingFailure.Storage)?.failedStop != null ->
                if (stoppingAgain?.isActive != true) {
                    stoppingAgain = save(sessionId) { recordingController.stopAgain(sessionId) }
                }
            else -> {
                recordingController.dismissFailure()
                dispatchResume(sessionId)
            }
        }
    }

    private fun retrySave() {
        pendingSaveSessionId = recordingController.state.value.sessionId
        viewModelScope.launch {
            recordingController.retrySave()
        }
    }

    /**
     * No recording under way, and none kept unsaved in the journal a new one would replace: the
     * kept one's card says why there is no Start, and no location prompt goes up for nothing.
     */
    private fun RecordingSessionState.canBeginRecording(): Boolean = !isActive && keptRecording == null

    /** Add Place's tip points at a chip that is there: not while the recording has no hike to join. */
    private fun RecordingSessionState.offersAddPlace(): Boolean =
        phase == RecordingPhase.RECORDING && !libraryUnavailable

    private data class DraftKeepsakes(
        val places: List<TrailPoint> = emptyList(),
        val photos: List<HikePhoto> = emptyList(),
        val tintHex: String = RouteTint.DEFAULT_HEX
    )

    private data class RecordingExtrasBundle(
        val draft: DraftKeepsakes,
        val pendingOpenPlaceId: String?,
        val pendingOpenPhotoId: String?,
        val isAddPlaceTipDue: Boolean,
        val motionAccessGranted: Boolean
    )

    /**
     * Either answer in the explanation is the one ask: the chip is not offered again. Continue is
     * also the hiker's agreement to the uses the explanation names ([MotionSensorsDisclosure]).
     */
    private fun answerMotionAccess(requestPrompt: Boolean) {
        dialogState.update { it.copy(showMotionAccessDisclosure = false, requestMotionAccess = requestPrompt) }
        viewModelScope.launch {
            if (requestPrompt) {
                // Unsaved, the counts serve Auto-Pause alone until the hiker agrees again in Settings.
                runCatching {
                    userSettingsRepository.setMotionDisclosureAccepted(MotionSensorsDisclosure.CURRENT_VERSION)
                }
            }
            // Unsaved, the worst case is the chip offered once more at the next recording.
            runCatching { userSettingsRepository.setMotionAccessAsked(true) }
        }
    }

    private data class RecordingDialogState(
        val stopDialogStep: RecordingStopStep? = null,
        val offeredTitle: String = "",
        val showDiscardDialog: Boolean = false,
        val askedStopSessionId: String? = null,
        val savedHikeId: HikeId? = null,
        val discardCompleted: Boolean = false,
        val discardedHikeId: HikeId? = null,
        val showMotionAccessDisclosure: Boolean = false,
        val requestMotionAccess: Boolean = false
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val DEFAULT_CLAIM_DEPTH = 1
        const val FOLLOW_ZOOM = 15.5
        const val START_ACTION = "START"
        const val RESUME_ACTION_PREFIX = "RESUME:"
    }
}
