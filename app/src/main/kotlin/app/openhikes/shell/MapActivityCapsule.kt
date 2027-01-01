package app.openhikes.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.CapsulePauseControl
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.MapActivityCapsuleControls
import app.openhikes.core.model.MapActivityCapsulePolicy
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopPromptState
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.WalkEndPromptState
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.RecordingDiscardConfirmationDialog
import app.openhikes.core.ui.components.RecordingStopConfirmDiscardDialog
import app.openhikes.core.ui.components.RecordingStopSaveDialog
import app.openhikes.core.ui.components.WalkEndConfirmationDialog
import app.openhikes.core.ui.components.WalkEndRefusedDialog
import app.openhikes.core.ui.components.WalkLocationUnavailableDialog
import app.openhikes.core.ui.components.WalkPermissionIssueDialog
import app.openhikes.core.ui.components.WalkPhaseRefusedDialog
import app.openhikes.core.ui.components.WalkStartRefusedDialog
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val CapsuleCornerRadius = 28.dp
private val CapsuleElevation = 4.dp
private val CapsulePadding = 4.dp
private val CapsuleButtonSpacing = 4.dp
private val CapsuleTouchTarget = 48.dp
private val CapsuleDotSize = 8.dp
private val CapsuleStatusHorizontalPadding = 12.dp
private val CapsuleCompactStatusHorizontalPadding = 8.dp
private val CapsuleStatusVerticalPadding = 4.dp
private val CapsuleStatusMinSingleRowWidth = 88.dp
private const val CAPSULE_CLOCK_TICK_MILLIS = 1_000L
private const val TABULAR_NUMERALS_FEATURE = "tnum"
private val EmptyRecordingSessionFlow: StateFlow<RecordingSessionState> =
    MutableStateFlow(RecordingSessionState())
private val EmptyRecordingStatsFlow: StateFlow<RecordingStatsSnapshot> =
    MutableStateFlow(RecordingStatsSnapshot())
private val StoredJunctionWarningsFlow: StateFlow<Boolean?> = MutableStateFlow(null)
private val RecordNeverWaitsFlow: StateFlow<Boolean> = MutableStateFlow(false)

/** A stacked capsule must still fit one button between the two padded edges. */
internal val Density.capsuleMinWidthPx: Int
    get() = CapsuleTouchTarget.roundToPx() + CapsulePadding.roundToPx() * 2

/**
 * Coarse activity state and callbacks supplied to [MapFloatingControls] for rendering the floating
 * Map Activity Capsule, Junction Warnings and Record. The capsule steps aside on the activity’s
 * own page. The map switch stays there too, showing [shownJunctionWarnings] during a save.
 * [isRecordWaitingFlow] tells whether a tap on Record is waiting for launch recovery.
 */
@Immutable
data class MapActivityChromeState(
    val recordingSessionFlow: StateFlow<RecordingSessionState> = EmptyRecordingSessionFlow,
    val recordingStatsFlow: StateFlow<RecordingStatsSnapshot> = EmptyRecordingStatsFlow,
    val recordingElapsedSecondsProvider: () -> Double = { 0.0 },
    val walkSession: TrailWalkSessionState = TrailWalkSessionState(),
    val walkActiveSecondsProvider: () -> Double = { 0.0 },
    val shownJunctionWarnings: StateFlow<Boolean?> = StoredJunctionWarningsFlow,
    val onToggleJunctionWarnings: (AskedWalkKey) -> Unit = {},
    val recordingOnTop: Boolean = false,
    val hikeOnTop: HikeId? = null,
    val isRecordWaitingFlow: StateFlow<Boolean> = RecordNeverWaitsFlow,
    val onStop: (MapActivityCapsuleControls) -> Unit = {},
    val onTogglePause: (MapActivityCapsuleControls) -> Unit = {},
    val onOpenActivity: (MapActivity) -> Unit = {}
)

/**
 * Dialog state owned by the shell for Stop/End confirmations raised from the Map Activity Capsule.
 * The dialog reads [recordingPrompt] itself, so a keystroke cannot invalidate the underlying map.
 * [isStartLost]: a recording never began, so there is no capsule to say so. [distanceUnit] is read by
 * the End question alone.
 */
@Immutable
internal data class ShellActivityCapsuleDialogsState(
    val recordingPrompt: () -> RecordingStopPromptState = { RecordingStopPromptState() },
    val walkPrompt: WalkEndPromptState = WalkEndPromptState(),
    val walkPermissionIssue: TrailWalkPermissionIssue? = null,
    val isStartLost: Boolean = false,
    val distanceUnit: () -> DistanceUnit = { DistanceUnit.METRIC }
)

/**
 * Action callbacks for Stop/End/Refusal dialogs raised from the Map Activity Capsule.
 */
@Immutable
internal data class ShellActivityCapsuleDialogCallbacks(
    val onRecordingNameDraftChanged: (String) -> Unit = {},
    val onRecordingSaveConfirmed: () -> Unit = {},
    val onRecordingDiscardFromNameDialog: () -> Unit = {},
    val onRecordingDiscardConfirmed: () -> Unit = {},
    val onDismissRecordingPrompt: () -> Unit = {},
    val onWalkEndConfirmed: () -> Unit = {},
    val onDismissWalkEndAsk: () -> Unit = {},
    val onDismissWalkEndRefused: () -> Unit = {},
    val onDismissWalkPhaseRefused: () -> Unit = {},
    val onDismissWalkPermissionIssue: () -> Unit = {},
    val onDismissLostStart: () -> Unit = {}
)

/**
 * Isolated observer slot for [MapActivityCapsule] so recording session phase transitions only
 * recompose the bottom-start chrome leaf while the capsule is eligible to show.
 *
 * Not [isEnabled], beside Settings, it still says what is under way, but none of its buttons acts. They
 * keep their colours: the scrim over the map already dims them.
 */
@Composable
internal fun MapActivityCapsuleSlot(
    activityChrome: MapActivityChromeState,
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true
) {
    val recordingSession by activityChrome.recordingSessionFlow.collectAsStateWithLifecycle()
    val walk = activityChrome.walkSession
    val controls = MapActivityCapsulePolicy.resolveControls(
        recordingActive = recordingSession.holdsRecording,
        recordingOnTop = activityChrome.recordingOnTop,
        recordingPhase = recordingSession.controlPhase,
        recordingStoppable = recordingSession.isStoppable,
        recordingHasSession = recordingSession.sessionStartedAtEpochMillis != null,
        walkedHikeId = walk.walkedHikeId,
        walkPhase = walk.controlPhase,
        hikeOnTop = activityChrome.hikeOnTop,
        recordingSessionId = recordingSession.sessionId,
        walkStartedAtEpochMillis = walk.walkStartedAtEpochMillis
    ) ?: return
    MapActivityCapsule(
        controls = controls,
        recordingSession = recordingSession,
        activityChrome = activityChrome,
        distanceUnit = distanceUnit,
        modifier = modifier,
        isEnabled = isEnabled
    )
}

/**
 * Material 3 Expressive floating mini-player displayed on the map when an active recording or trail
 * walk is underway and its own screen is not currently on top.
 *
 * High-frequency stats and 1 Hz elapsed timers are isolated to leaf composables and are never
 * subscribed when the capsule is hidden.
 */
@Composable
internal fun MapActivityCapsule(
    controls: MapActivityCapsuleControls,
    recordingSession: RecordingSessionState,
    activityChrome: MapActivityChromeState,
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true
) {
    val actionButtonCount = (if (controls.offersStop) 1 else 0) + (if (controls.pause != null) 1 else 0)
    val singleRowMinWidth = CapsulePadding * 2 +
        CapsuleTouchTarget * actionButtonCount +
        CapsuleButtonSpacing * actionButtonCount +
        CapsuleStatusMinSingleRowWidth
    BoxWithConstraints(modifier = modifier) {
        val useSingleRow = maxWidth >= singleRowMinWidth
        Surface(
            shape = RoundedCornerShape(CapsuleCornerRadius),
            color = MaterialTheme.colorScheme.mapControlSurface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = CapsuleElevation
        ) {
            if (useSingleRow) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CapsuleButtonSpacing),
                    modifier = Modifier.padding(CapsulePadding)
                ) {
                    if (controls.offersStop) {
                        CapsuleStopButton(
                            isWalk = controls.activity is MapActivity.Walk,
                            isEnabled = isEnabled,
                            onClick = { activityChrome.onStop(controls) }
                        )
                    }
                    controls.pause?.let { pauseControl ->
                        CapsulePauseButton(
                            pauseControl = pauseControl,
                            isWalk = controls.activity is MapActivity.Walk,
                            isEnabled = isEnabled,
                            onClick = { activityChrome.onTogglePause(controls) }
                        )
                    }
                    CapsuleStatusButton(
                        activity = controls.activity,
                        recordingSession = recordingSession,
                        activityChrome = activityChrome,
                        distanceUnit = distanceUnit,
                        isEnabled = isEnabled,
                        onClick = { activityChrome.onOpenActivity(controls.activity) },
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            } else {
                CapsuleCompactStackedContent(
                    controls = controls,
                    recordingSession = recordingSession,
                    activityChrome = activityChrome,
                    distanceUnit = distanceUnit,
                    isEnabled = isEnabled,
                    hasActionButtons = actionButtonCount > 0,
                    maxWidthPx = constraints.maxWidth
                )
            }
        }
    }
}

@Composable
private fun CapsuleCompactStackedContent(
    controls: MapActivityCapsuleControls,
    recordingSession: RecordingSessionState,
    activityChrome: MapActivityChromeState,
    distanceUnit: DistanceUnit,
    isEnabled: Boolean,
    hasActionButtons: Boolean,
    maxWidthPx: Int
) {
    val horizontalPadding = if (maxWidthPx >= LocalDensity.current.capsuleMinWidthPx) CapsulePadding else 0.dp
    Column(
        verticalArrangement = Arrangement.spacedBy(CapsuleButtonSpacing),
        modifier = Modifier.padding(horizontal = horizontalPadding, vertical = CapsulePadding)
    ) {
        CapsuleStatusButton(
            activity = controls.activity,
            recordingSession = recordingSession,
            activityChrome = activityChrome,
            distanceUnit = distanceUnit,
            isEnabled = isEnabled,
            onClick = { activityChrome.onOpenActivity(controls.activity) },
            horizontalPadding = CapsuleCompactStatusHorizontalPadding
        )
        if (hasActionButtons) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(CapsuleButtonSpacing),
                verticalArrangement = Arrangement.spacedBy(CapsuleButtonSpacing)
            ) {
                if (controls.offersStop) {
                    CapsuleStopButton(
                        isWalk = controls.activity is MapActivity.Walk,
                        isEnabled = isEnabled,
                        onClick = { activityChrome.onStop(controls) }
                    )
                }
                controls.pause?.let { pauseControl ->
                    CapsulePauseButton(
                        pauseControl = pauseControl,
                        isWalk = controls.activity is MapActivity.Walk,
                        isEnabled = isEnabled,
                        onClick = { activityChrome.onTogglePause(controls) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CapsuleStopButton(isWalk: Boolean, isEnabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(
        if (isWalk) R.string.activity_capsule_end_walk else R.string.activity_capsule_stop_recording
    )
    FilledIconButton(
        onClick = onClick,
        enabled = isEnabled,
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            disabledContainerColor = MaterialTheme.colorScheme.error,
            disabledContentColor = MaterialTheme.colorScheme.onError
        ),
        modifier = Modifier
            .defaultMinSize(minWidth = CapsuleTouchTarget, minHeight = CapsuleTouchTarget)
            .testTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Stop),
            contentDescription = label
        )
    }
}

@Composable
private fun CapsulePauseButton(
    pauseControl: CapsulePauseControl,
    isWalk: Boolean,
    isEnabled: Boolean,
    onClick: () -> Unit
) {
    val iconRes = when (pauseControl) {
        CapsulePauseControl.PAUSE -> OpenHikesIcons.Pause
        CapsulePauseControl.RESUME -> OpenHikesIcons.PlayArrow
    }
    val label = stringResource(
        when (pauseControl to isWalk) {
            CapsulePauseControl.PAUSE to false -> R.string.activity_capsule_pause_recording
            CapsulePauseControl.RESUME to false -> R.string.activity_capsule_resume_recording
            CapsulePauseControl.PAUSE to true -> R.string.activity_capsule_pause_walk
            else -> R.string.activity_capsule_resume_walk
        }
    )
    FilledTonalIconButton(
        onClick = onClick,
        enabled = isEnabled,
        shape = CircleShape,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            disabledContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            disabledContentColor = MaterialTheme.colorScheme.onSecondaryContainer
        ),
        modifier = Modifier
            .defaultMinSize(minWidth = CapsuleTouchTarget, minHeight = CapsuleTouchTarget)
            .testTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = label
        )
    }
}

@Composable
private fun CapsuleStatusButton(
    activity: MapActivity,
    recordingSession: RecordingSessionState,
    activityChrome: MapActivityChromeState,
    distanceUnit: DistanceUnit,
    isEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = CapsuleStatusHorizontalPadding
) {
    val openLabel = stringResource(R.string.activity_capsule_open_action)
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .clip(RoundedCornerShape(CapsuleCornerRadius))
            .defaultMinSize(minWidth = CapsuleTouchTarget, minHeight = CapsuleTouchTarget)
            .clickable(enabled = isEnabled, role = Role.Button, onClickLabel = openLabel, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = horizontalPadding, vertical = CapsuleStatusVerticalPadding)
            .testTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS)
    ) {
        when (activity) {
            MapActivity.Recording -> RecordingCapsuleStatusContent(
                session = recordingSession,
                statsFlow = activityChrome.recordingStatsFlow,
                elapsedSecondsProvider = activityChrome.recordingElapsedSecondsProvider,
                distanceUnit = distanceUnit
            )
            is MapActivity.Walk -> WalkCapsuleStatusContent(
                phase = activityChrome.walkSession.phase,
                isLocationOff = activityChrome.walkSession.isLocationOff,
                activeSecondsProvider = activityChrome.walkActiveSecondsProvider
            )
        }
    }
}

@Composable
private fun RecordingCapsuleStatusContent(
    session: RecordingSessionState,
    statsFlow: StateFlow<RecordingStatsSnapshot>,
    elapsedSecondsProvider: () -> Double,
    distanceUnit: DistanceUnit
) {
    CapsuleStatusColumn(
        dotColor = recordingDotColor(session.phase),
        title = if (session.isLocationOff) {
            stringResource(CoreUiR.string.location_off_title)
        } else {
            recordingPhaseTitle(session.phase, session.isAutoPaused)
        }
    ) {
        RecordingCapsuleFiguresLeaf(
            phase = session.phase,
            hasSession = session.sessionStartedAtEpochMillis != null,
            statsFlow = statsFlow,
            elapsedSecondsProvider = elapsedSecondsProvider,
            distanceUnit = distanceUnit
        )
    }
}

@Composable
private fun WalkCapsuleStatusContent(
    phase: TrailWalkPhase?,
    isLocationOff: Boolean,
    activeSecondsProvider: () -> Double
) {
    val isLive = phase == TrailWalkPhase.FOLLOWING
    CapsuleStatusColumn(
        dotColor = if (isLive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        title = stringResource(
            when {
                isLocationOff -> CoreUiR.string.location_off_title
                isLive -> R.string.activity_capsule_walk_active
                else -> R.string.activity_capsule_walk_paused
            }
        )
    ) {
        WalkCapsuleFiguresLeaf(
            isRunning = isLive,
            activeSecondsProvider = activeSecondsProvider
        )
    }
}

@Composable
private fun CapsuleStatusColumn(dotColor: Color, title: String, figures: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.Center) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(CapsuleDotSize)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        figures()
    }
}

@Composable
private fun RecordingCapsuleFiguresLeaf(
    phase: RecordingPhase,
    hasSession: Boolean,
    statsFlow: StateFlow<RecordingStatsSnapshot>,
    elapsedSecondsProvider: () -> Double,
    distanceUnit: DistanceUnit
) {
    val stats by statsFlow.collectAsStateWithLifecycle()
    val isRunning = hasSession && (phase == RecordingPhase.RECORDING || phase == RecordingPhase.WAITING_FOR_FIX)
    var elapsedSeconds by remember(phase, hasSession) { mutableDoubleStateOf(elapsedSecondsProvider()) }

    LaunchedEffect(isRunning, hasSession) {
        elapsedSeconds = elapsedSecondsProvider()
        while (isRunning) {
            delay(CAPSULE_CLOCK_TICK_MILLIS)
            elapsedSeconds = elapsedSecondsProvider()
        }
    }

    val roundedSeconds = elapsedSeconds.roundToLong().coerceAtLeast(0L).toDouble()
    val distanceText = HikeMetricsFormatter.formatDistance(stats.distanceMeters, distanceUnit)
    val spokenDistance = HikeMetricsFormatter.formatSpokenDistance(stats.distanceMeters, distanceUnit)
    val displayText = if (hasSession) {
        stringResource(
            R.string.activity_capsule_figures_pair,
            HikeMetricsFormatter.formatDuration(roundedSeconds),
            distanceText
        )
    } else {
        distanceText
    }
    val spokenText = if (hasSession) {
        stringResource(
            R.string.activity_capsule_spoken_figures_pair,
            HikeMetricsFormatter.formatSpokenDuration(roundedSeconds),
            spokenDistance
        )
    } else {
        spokenDistance
    }

    Text(
        text = displayText,
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TABULAR_NUMERALS_FEATURE),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { contentDescription = spokenText }
    )
}

@Composable
private fun WalkCapsuleFiguresLeaf(isRunning: Boolean, activeSecondsProvider: () -> Double) {
    var activeSeconds by remember(isRunning) { mutableDoubleStateOf(activeSecondsProvider()) }

    LaunchedEffect(isRunning) {
        activeSeconds = activeSecondsProvider()
        while (isRunning) {
            delay(CAPSULE_CLOCK_TICK_MILLIS)
            activeSeconds = activeSecondsProvider()
        }
    }

    val roundedSeconds = activeSeconds.roundToLong().coerceAtLeast(0L).toDouble()
    val displayText = HikeMetricsFormatter.formatDuration(roundedSeconds)
    val spokenText = HikeMetricsFormatter.formatSpokenDuration(roundedSeconds)
    Text(
        text = displayText,
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TABULAR_NUMERALS_FEATURE),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { contentDescription = spokenText }
    )
}

@Composable
private fun recordingDotColor(phase: RecordingPhase): Color = when (phase) {
    RecordingPhase.RECORDING,
    RecordingPhase.FAILED -> MaterialTheme.colorScheme.error
    RecordingPhase.WAITING_FOR_FIX -> MaterialTheme.colorScheme.tertiary
    RecordingPhase.SAVING,
    RecordingPhase.RECOVERING -> MaterialTheme.colorScheme.primary
    RecordingPhase.IDLE,
    RecordingPhase.PAUSED -> MaterialTheme.colorScheme.outline
}

@Composable
private fun recordingPhaseTitle(phase: RecordingPhase, isAutoPaused: Boolean): String = when (phase) {
    RecordingPhase.WAITING_FOR_FIX -> stringResource(R.string.activity_capsule_recording_waiting)
    RecordingPhase.RECORDING -> stringResource(R.string.activity_capsule_recording_active)
    RecordingPhase.PAUSED -> stringResource(
        if (isAutoPaused) {
            R.string.activity_capsule_recording_auto_paused
        } else {
            R.string.activity_capsule_recording_paused
        }
    )
    RecordingPhase.RECOVERING -> stringResource(R.string.activity_capsule_recording_recovering)
    RecordingPhase.SAVING -> stringResource(R.string.activity_capsule_recording_saving)
    RecordingPhase.FAILED -> stringResource(R.string.activity_capsule_recording_failed)
    RecordingPhase.IDLE -> stringResource(R.string.activity_capsule_recording_active)
}

/**
 * Renders the Stop, Discard, End, Refusal, and Permission dialogs initiated from the floating Map
 * Activity Capsule on top of the shell stage.
 */
@Composable
internal fun ShellActivityCapsuleDialogs(
    state: ShellActivityCapsuleDialogsState,
    callbacks: ShellActivityCapsuleDialogCallbacks,
    isRecordingOnTop: Boolean
) {
    LostStartDialogHost(state.isStartLost, isRecordingOnTop, callbacks.onDismissLostStart)
    val prompt = state.recordingPrompt
    val step by remember(prompt) { derivedStateOf { prompt().step } }
    val confirmingDiscard by remember(prompt) { derivedStateOf { prompt().isConfirmingDiscard } }
    when (step) {
        RecordingStopStep.ASK_NAME -> RecordingStopSaveDialog(
            nameDraft = { prompt().nameDraft },
            onNameDraftChange = callbacks.onRecordingNameDraftChanged,
            onSave = callbacks.onRecordingSaveConfirmed,
            onDiscard = callbacks.onRecordingDiscardFromNameDialog,
            onKeepRecording = callbacks.onDismissRecordingPrompt
        )
        RecordingStopStep.CONFIRM_DISCARD -> RecordingStopConfirmDiscardDialog(
            onConfirmDiscard = callbacks.onRecordingDiscardConfirmed,
            onKeepRecording = callbacks.onDismissRecordingPrompt
        )
        RecordingStopStep.END_EMPTY,
        null -> Unit
    }
    if (confirmingDiscard) {
        RecordingDiscardConfirmationDialog(
            onConfirmDiscard = callbacks.onRecordingDiscardConfirmed,
            onKeepRecording = callbacks.onDismissRecordingPrompt
        )
    }
    if (state.walkPrompt.isAskingEnd) {
        WalkEndConfirmationDialog(
            distanceUnit = state.distanceUnit(),
            onConfirm = callbacks.onWalkEndConfirmed,
            onDismiss = callbacks.onDismissWalkEndAsk
        )
    }
    if (state.walkPrompt.isEndRefused) {
        WalkEndRefusedDialog(onDismiss = callbacks.onDismissWalkEndRefused)
    }
    state.walkPrompt.refusedPhase?.let { phase ->
        WalkPhaseRefusedDialog(
            requestedPhase = phase,
            onDismiss = callbacks.onDismissWalkPhaseRefused
        )
    }
    state.walkPermissionIssue?.let { issue ->
        if (issue == TrailWalkPermissionIssue.LOCATION_UNAVAILABLE) {
            WalkLocationUnavailableDialog(onDismiss = callbacks.onDismissWalkPermissionIssue)
        } else {
            WalkPermissionIssueDialog(
                requiresPrecise = issue == TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED,
                onDismiss = callbacks.onDismissWalkPermissionIssue
            )
        }
    }
}

/**
 * Says over the map that the recording the hiker asked for never began. Not over the recording
 * screen, which says it itself, with why and a way to try again.
 */
@Composable
internal fun LostStartDialogHost(isStartLost: Boolean, isRecordingOnTop: Boolean, onDismiss: () -> Unit) {
    if (isStartLost && !isRecordingOnTop) WalkStartRefusedDialog(onDismiss = onDismiss)
}
