package app.openhikes.feature.recording

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStateAtLeast
import app.openhikes.core.data.PreparedShareFile
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RouteSegment
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.components.HikePhotoStrip
import app.openhikes.core.ui.components.collectAsCurrentValue
import app.openhikes.core.ui.format.ClockPreferenceEffect
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import app.openhikes.core.ui.permission.PreciseLocationRequestEffect
import app.openhikes.core.ui.permission.PreciseLocationRequests
import app.openhikes.core.ui.share.HikeFileShareSheet
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Stateful destination entry for live trail recording, wiring permissions, keep-screen-awake,
 * and one-shot save/discard navigation outcomes.
 */
@Composable
fun RecordingRoute(
    onBack: () -> Unit,
    onSaved: (HikeId) -> Unit,
    onDiscarded: (HikeId?) -> Unit,
    modifier: Modifier = Modifier,
    onOpenPlace: (HikeId, String) -> Unit = { _, _ -> },
    onOpenPhoto: (HikeId, String) -> Unit = { _, _ -> },
    weatherChip: @Composable () -> Unit = {},
    viewModel: RecordingViewModel = hiltViewModel()
) {
    InteractionHapticsEffect(viewModel.pinHaptics)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val stopNameDraft = viewModel.stopNameDraft.collectAsCurrentValue()
    ClockPreferenceEffect(viewModel::onClockPreferenceChanged)
    LifecycleResumeEffect(viewModel.uiState) {
        val starts = viewModel.takeStartsWhileResumed()
        onPauseOrDispose { starts.cancel() }
    }
    RecordingRouteEffects(
        uiState = uiState,
        locationRequests = viewModel.locationRequests,
        onPermissionResult = { grantedFine ->
            viewModel.onAction(RecordingAction.PermissionResult(grantedFine = grantedFine))
        },
        onConsumeNavigation = viewModel::consumeNavigation,
        onSaved = onSaved,
        onDiscarded = onDiscarded,
        onConsumeOpenPlace = viewModel::consumePendingOpenPlace,
        onOpenPlace = onOpenPlace,
        onConsumeOpenPhoto = viewModel::consumePendingOpenPhoto,
        onOpenPhoto = onOpenPhoto
    )
    // A failure is read at the message itself. A lowered sheet may show only the header.
    if (uiState.session.failure == null) {
        RecordingScreenSeenEffect(session = uiState.session, onSeen = viewModel::onScreenSeen)
    }
    RecordingKeptShareEffect(
        pendingShare = uiState.keptCard.pendingShare,
        onShareSheetOpened = viewModel::onKeptShareOpened
    )
    RecordingMotionAccessEffect(
        requestMotionAccess = uiState.requestMotionAccess,
        onPromptShown = { viewModel.onAction(RecordingAction.MotionAccessPromptShown) },
        onAnswered = { viewModel.onAction(RecordingAction.MotionAccessAnswered) }
    )
    RecordingScreen(
        uiState = uiState,
        statsFlow = viewModel.stats,
        elapsedSecondsProvider = viewModel::currentElapsedSeconds,
        onBack = onBack,
        onAction = viewModel::onAction,
        onOpenPlace = { placeId ->
            uiState.activeHikeId?.let { hikeId -> onOpenPlace(hikeId, placeId) }
        },
        onOpenPhoto = { photoId ->
            uiState.activeHikeId?.let { hikeId -> onOpenPhoto(hikeId, photoId) }
        },
        weatherChip = weatherChip,
        loadPhotoThumbnailBytes = viewModel::loadPhotoThumbnailBytes,
        modifier = modifier,
        stopNameDraft = stopNameDraft
    )
}

@Suppress("LongParameterList")
@Composable
private fun RecordingRouteEffects(
    uiState: RecordingUiState,
    locationRequests: PreciseLocationRequests,
    onPermissionResult: (Boolean) -> Unit,
    onConsumeNavigation: () -> Unit,
    onSaved: (HikeId) -> Unit,
    onDiscarded: (HikeId?) -> Unit,
    onConsumeOpenPlace: () -> Unit,
    onOpenPlace: (HikeId, String) -> Unit,
    onConsumeOpenPhoto: () -> Unit,
    onOpenPhoto: (HikeId, String) -> Unit
) {
    val view = LocalView.current
    PreciseLocationRequestEffect(
        requests = locationRequests,
        onAnswered = { grantedFine, _ -> onPermissionResult(grantedFine) }
    )
    LaunchedEffect(uiState.savedHikeId, uiState.discardCompleted) {
        uiState.savedHikeId?.let { hikeId ->
            onConsumeNavigation()
            onSaved(hikeId)
        }
        if (uiState.discardCompleted) {
            val discardedId = uiState.discardedHikeId
            onConsumeNavigation()
            onDiscarded(discardedId)
        }
    }
    LaunchedEffect(uiState.pendingOpenPlaceId, uiState.activeHikeId) {
        val placeId = uiState.pendingOpenPlaceId ?: return@LaunchedEffect
        val hikeId = uiState.activeHikeId ?: return@LaunchedEffect
        onConsumeOpenPlace()
        onOpenPlace(hikeId, placeId)
    }
    LaunchedEffect(uiState.pendingOpenPhotoId, uiState.activeHikeId) {
        val photoId = uiState.pendingOpenPhotoId ?: return@LaunchedEffect
        val hikeId = uiState.activeHikeId ?: return@LaunchedEffect
        onConsumeOpenPhoto()
        onOpenPhoto(hikeId, photoId)
    }
    DisposableEffect(view, uiState.keepScreenAwake, uiState.session.isActive) {
        view.keepScreenOn = uiState.keepScreenAwake && uiState.session.isActive
        onDispose { view.keepScreenOn = false }
    }
}

/** Long enough to read one sentence. */
private const val SCREEN_READ_MILLIS = 3_000L

/**
 * Says so once the screen has been in front for as long as it takes to read what it says of the
 * recording now: a notification of the same is over then, and none is owed.
 */
@Composable
internal fun RecordingScreenSeenEffect(session: RecordingSessionState, onSeen: (RecordingSessionState) -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(
        session.sessionId,
        session.phase,
        session.failure,
        session.recoveryState,
        session.keptRecording
    ) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(SCREEN_READ_MILLIS)
            onSeen(session)
        }
    }
}

/** Hands the kept hike's GPX file, once written, to Android's share sheet. */
@Composable
private fun RecordingKeptShareEffect(pendingShare: PreparedShareFile?, onShareSheetOpened: (Boolean) -> Unit) {
    val context = LocalContext.current
    val title = stringResource(R.string.recording_kept_share_gpx)
    LaunchedEffect(pendingShare) {
        val prepared = pendingShare ?: return@LaunchedEffect
        onShareSheetOpened(
            HikeFileShareSheet.open(
                context = context,
                file = prepared.file,
                displayName = prepared.displayName,
                mimeType = prepared.mimeType,
                title = title
            )
        )
    }
}

/**
 * Puts up Android's physical activity prompt once the hiker has read the in-app explanation and
 * chosen Continue: never by itself, and never alongside the location prompt. Declined, recording
 * goes on exactly as before, on GPS alone; Settings can ask again.
 */
@Composable
private fun RecordingMotionAccessEffect(
    requestMotionAccess: Boolean,
    onPromptShown: () -> Unit,
    onAnswered: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { onAnswered() }

    LaunchedEffect(requestMotionAccess) {
        if (!requestMotionAccess) return@LaunchedEffect
        lifecycleOwner.withStateAtLeast(Lifecycle.State.RESUMED) {}
        onPromptShown()
        permissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
    }
}

/**
 * Stateless live recording screen shared across runtime, Compose UI tests, previews, and
 * screenshot tests. [stopNameDraft] reads the live text independently of [uiState].
 */
@Suppress("LongParameterList")
@Composable
fun RecordingScreen(
    uiState: RecordingUiState,
    statsFlow: StateFlow<RecordingStatsSnapshot>,
    elapsedSecondsProvider: () -> Double,
    onBack: () -> Unit,
    onAction: (RecordingAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenPlace: (String) -> Unit = {},
    onOpenPhoto: (String) -> Unit = {},
    weatherChip: @Composable () -> Unit = {},
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray? = { null },
    stopNameDraft: () -> String = { uiState.stopNameDraft }
) {
    // The header and the list take only what they draw, so typing in the name question, whose draft
    // is in uiState, runs the question and not the sheet behind it.
    val sheetActions = remember(uiState.takesKeepsakes, uiState.offersMotionSensors, onAction) {
        uiState.sheetContextActions(onAction)
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.RECORDING_SCREEN)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            RecordingHeaderBar(
                session = uiState.session,
                statsFlow = statsFlow,
                sheetActions = sheetActions,
                onBack = onBack,
                weatherChip = weatherChip
            )
            RecordingSheetList(
                session = uiState.session,
                keptCard = uiState.keptCard,
                distanceUnit = uiState.distanceUnit,
                showAddPlaceTip = uiState.showAddPlaceTip,
                photos = uiState.photos,
                places = uiState.places,
                statsFlow = statsFlow,
                elapsedSecondsProvider = elapsedSecondsProvider,
                onAction = onAction,
                onOpenPlace = onOpenPlace,
                onOpenPhoto = onOpenPhoto,
                loadPhotoThumbnailBytes = loadPhotoThumbnailBytes,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
        }
        RecordingDialogs(uiState = uiState, stopNameDraft = stopNameDraft, onAction = onAction)
    }
}

@Suppress("LongParameterList")
@Composable
private fun RecordingSheetList(
    session: RecordingSessionState,
    keptCard: KeptRecordingCardState,
    distanceUnit: DistanceUnit,
    showAddPlaceTip: Boolean,
    photos: List<HikePhoto>,
    places: List<TrailPoint>,
    statsFlow: StateFlow<RecordingStatsSnapshot>,
    elapsedSecondsProvider: () -> Double,
    onAction: (RecordingAction) -> Unit,
    onOpenPlace: (String) -> Unit,
    onOpenPhoto: (String) -> Unit,
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        addRecordingCoreItems(
            session = session,
            keptCard = keptCard,
            distanceUnit = distanceUnit,
            showAddPlaceTip = showAddPlaceTip,
            statsFlow = statsFlow,
            elapsedSecondsProvider = elapsedSecondsProvider,
            onAction = onAction
        )
        addRecordingKeepsakeItems(
            photos = photos,
            places = places,
            distanceUnit = distanceUnit,
            loadPhotoThumbnailBytes = loadPhotoThumbnailBytes,
            onOpenPhoto = onOpenPhoto,
            onOpenPlace = onOpenPlace
        )
    }
}

@Suppress("LongParameterList")
private fun androidx.compose.foundation.lazy.LazyListScope.addRecordingCoreItems(
    session: RecordingSessionState,
    keptCard: KeptRecordingCardState,
    distanceUnit: DistanceUnit,
    showAddPlaceTip: Boolean,
    statsFlow: StateFlow<RecordingStatsSnapshot>,
    elapsedSecondsProvider: () -> Double,
    onAction: (RecordingAction) -> Unit
) {
    item(key = "trail_line") {
        RecordingTrailLine(phase = session.phase, statsFlow = statsFlow)
    }
    item(key = "recovery") {
        RecordingRecoveryNotice(
            recoveryState = session.recoveryState,
            distanceUnit = distanceUnit,
            onDismiss = { onAction(RecordingAction.DismissRecoveryNotice) }
        )
    }
    session.failure?.let { failure ->
        item(key = "failure") {
            RecordingFailureBanner(
                failure = failure,
                session = session,
                onAction = onAction
            )
        }
    }
    // Added only when shown: an empty item still takes the list's spacing.
    if (session.libraryUnavailable && session.isActive) {
        item(key = "library_unavailable") { RecordingLibraryUnavailableNotice() }
    }
    item(key = "conditions") { RecordingConditionsNotice(session = session) }
    item(key = "controls") {
        RecordingControlsBar(
            session = session,
            keptCard = keptCard,
            distanceUnit = distanceUnit,
            onAction = onAction
        )
    }
    if (showAddPlaceTip) {
        item(key = "add_place_tip") {
            FirstRunTipCard(
                tip = FirstRunTip.ADD_PLACE,
                onDismiss = { onAction(RecordingAction.DismissAddPlaceTip) }
            )
        }
    }
    if (session.phase != RecordingPhase.IDLE) {
        item(key = "stats") {
            RecordingStatsSection(
                phase = session.phase,
                statsFlow = statsFlow,
                distanceUnit = distanceUnit,
                elapsedSecondsProvider = elapsedSecondsProvider
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.addRecordingKeepsakeItems(
    photos: List<HikePhoto>,
    places: List<TrailPoint>,
    distanceUnit: DistanceUnit,
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onOpenPhoto: (String) -> Unit,
    onOpenPlace: (String) -> Unit
) {
    if (photos.isNotEmpty()) {
        item(key = "photos") {
            RecordingPhotosSection(
                photos = photos,
                loadThumbnailBytes = loadPhotoThumbnailBytes,
                onOpenPhoto = onOpenPhoto
            )
        }
    }
    if (places.isNotEmpty()) {
        item(key = "places") {
            RecordingPlacesSection(
                places = places,
                distanceUnit = distanceUnit,
                onOpenPlace = onOpenPlace
            )
        }
    }
}

@Composable
private fun RecordingPhotosSection(
    photos: List<HikePhoto>,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onOpenPhoto: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.recording_photos_section_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            HikePhotoStrip(
                photos = photos,
                loadThumbnailBytes = loadThumbnailBytes,
                onPhotoClick = { photo -> onOpenPhoto(photo.id) },
                contentPadding = PaddingValues(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Suppress("UnusedPrivateFunction")
@Preview(showBackground = true)
@Composable
private fun RecordingScreenActivePreview() {
    val statsFlow = remember {
        MutableStateFlow(
            RecordingStatsSnapshot(
                distanceMeters = 3_420.0,
                recordedDurationSeconds = 2_820.0,
                movingSeconds = 2_640.0,
                elevationGainMeters = 245.0,
                averageSpeedMps = 1.29,
                recentSpeedMps = 1.45,
                horizontalAccuracyMeters = 4.0,
                pointCount = 128,
                segments = listOf(
                    RouteSegment(distanceMeters = 2_000.0, durationSeconds = 1_620.0, stopSeconds = 180.0),
                    RouteSegment(distanceMeters = 1_420.0, durationSeconds = 1_020.0)
                )
            )
        )
    }
    OpenHikesTheme(dynamicColor = false) {
        RecordingScreen(
            uiState = RecordingUiState(
                session = RecordingSessionState(
                    phase = RecordingPhase.RECORDING,
                    sessionId = "preview-session"
                )
            ),
            statsFlow = statsFlow,
            elapsedSecondsProvider = { 2_820.0 },
            onBack = {},
            onAction = {}
        )
    }
}

@Suppress("UnusedPrivateFunction")
@Preview(showBackground = true)
@Composable
private fun RecordingScreenRetrySavePreview() {
    val statsFlow = remember {
        MutableStateFlow(
            RecordingStatsSnapshot(
                distanceMeters = 1_240.0,
                recordedDurationSeconds = 900.0,
                movingSeconds = 850.0,
                pointCount = 34
            )
        )
    }
    OpenHikesTheme(dynamicColor = false) {
        RecordingScreen(
            uiState = RecordingUiState(
                session = RecordingSessionState(
                    phase = RecordingPhase.FAILED,
                    sessionId = "preview-failed",
                    failure = RecordingFailure.Save("Database busy"),
                    canRetrySave = true
                )
            ),
            statsFlow = statsFlow,
            elapsedSecondsProvider = { 900.0 },
            onBack = {},
            onAction = {}
        )
    }
}
