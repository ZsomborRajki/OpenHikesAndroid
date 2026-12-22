package app.openhikes.wear.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter

/**
 * The phone's hike on the wrist. Stateless: [state] in, presses out.
 *
 * Reads the held reading and the waiting press; the running clock is read only by its own leaf.
 * Every press carries the token of the recording on screen when it was made, never a later one.
 * Stop asks first, because a tap on a wet wrist must not end a walk, and its question belongs to
 * the recording it was asked on. A reading that names no recording offers no buttons: the phone
 * refuses a press without a token, and one that ignored it would act on whatever it runs then.
 */
@Composable
fun PhoneRecordingScreen(
    state: WatchPhoneLinkState,
    onPress: (WatchRecordingAction, String) -> Unit,
    onAcknowledgeRefusal: () -> Unit,
    modifier: Modifier = Modifier,
    nowMonotonicMillis: () -> Long = SystemClock::elapsedRealtime
) {
    val stopConfirmation = rememberStopConfirmation(state.display)
    val listState = rememberWatchListState()
    // The note stands under the title and is brought into view: a lazy list draws, and TalkBack
    // reads out, nothing that is scrolled away, and the button pressed may be further down.
    val refusalNote: ScalingLazyListScope.() -> Unit = { refusalItem(state.wait, onAcknowledgeRefusal) }
    LaunchedEffect(state.wait.refusal, state.wait.refusedCommandId) {
        if (state.wait.refusal != null) listState.animateScrollToItem(0)
    }
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = null,
            modifier = Modifier.fillMaxWidth()
        ) {
            when (val display = state.display) {
                is WatchPhoneRecordingDisplay.Active -> activeItems(
                    display = display,
                    nowMonotonicMillis = nowMonotonicMillis,
                    onPress = onPress,
                    onStop = { stopConfirmation.askFor(display) },
                    refusalNote = refusalNote
                )
                WatchPhoneRecordingDisplay.Checking -> checkingItems(refusalNote)
                WatchPhoneRecordingDisplay.OutOfReach ->
                    messageItems(R.string.phone_out_of_reach_title, R.string.phone_out_of_reach_body, refusalNote)
                WatchPhoneRecordingDisplay.NotRecording ->
                    messageItems(R.string.phone_not_recording_title, R.string.phone_not_recording_body, refusalNote)
            }
        }
    }
    StopConfirmation(
        visible = stopConfirmation.visible,
        onConfirm = { stopConfirmation.confirm { onPress(WatchRecordingAction.STOP, it) } },
        onDismiss = stopConfirmation::dismiss
    )
}

/**
 * Ties the Stop question to the recording the hiker tapped Stop on: its token and the instant the
 * watch began holding it without a break ([HeldPhoneRecording.heldSinceMonotonicMillis]), kept
 * across recompositions and activity recreation. The question shows only while the same unbroken
 * hold is on screen, so a replacement, a loss, or an expiry dismisses it for good, even one this
 * composition never saw because it happened while the screen was stopped or recreated.
 */
@Composable
private fun rememberStopConfirmation(display: WatchPhoneRecordingDisplay): StopConfirmationState {
    val active = display as? WatchPhoneRecordingDisplay.Active
    val confirmingToken = rememberSaveable { mutableStateOf<String?>(null) }
    val confirmingHeldSince = rememberSaveable { mutableStateOf<Long?>(null) }
    val targetToken = confirmingToken.value?.takeIf {
        active != null &&
            it == active.recording.recordingToken &&
            confirmingHeldSince.value == active.held.heldSinceMonotonicMillis
    }
    if (confirmingToken.value != null && targetToken == null) {
        SideEffect {
            confirmingToken.value = null
            confirmingHeldSince.value = null
        }
    }
    return StopConfirmationState(
        targetToken = targetToken,
        confirmingToken = confirmingToken,
        confirmingHeldSince = confirmingHeldSince
    )
}

private class StopConfirmationState(
    private val targetToken: String?,
    private val confirmingToken: MutableState<String?>,
    private val confirmingHeldSince: MutableState<Long?>
) {
    val visible: Boolean
        get() = targetToken != null

    fun askFor(display: WatchPhoneRecordingDisplay.Active) {
        val token = display.recording.recordingToken ?: return
        confirmingToken.value = token
        confirmingHeldSince.value = display.held.heldSinceMonotonicMillis
    }

    fun confirm(onConfirm: (String) -> Unit) {
        if (targetToken != null && confirmingToken.value == targetToken) {
            dismiss()
            onConfirm(targetToken)
        }
    }

    fun dismiss() {
        confirmingToken.value = null
        confirmingHeldSince.value = null
    }
}

private fun ScalingLazyListScope.activeItems(
    display: WatchPhoneRecordingDisplay.Active,
    nowMonotonicMillis: () -> Long,
    onPress: (WatchRecordingAction, String) -> Unit,
    onStop: () -> Unit,
    refusalNote: ScalingLazyListScope.() -> Unit
) {
    val recording = display.recording
    // What a glance at the wrist looks for comes first and stays in view without a scroll on a
    // small round watch at the largest font: the state in a short line, the clock and the distance
    // together, then Pause or Resume and Stop. The trail and the pause note follow below the fold.
    item {
        Text(
            text = stringResource(
                if (display.isPaused) R.string.phone_paused_title else R.string.phone_recording_title
            ),
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .watchListTextPadding()
                .semantics { heading() }
        )
    }
    refusalNote()
    item {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PhoneRecordingClock(held = display.held, nowMonotonicMillis = nowMonotonicMillis)
            Text(
                text = WatchFigureFormatter.distance(
                    LocalResources.current,
                    recording.distanceMeters,
                    recording.distanceUnit
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag(WatchTestTags.DISTANCE)
            )
        }
    }
    item { RecordingControls(display = display, onPress = onPress, onStop = onStop) }
    if (recording.trailName != null) {
        item {
            Text(
                text = WatchFigureFormatter.trailLine(LocalResources.current, recording).orEmpty(),
                style = MaterialTheme.typography.bodySmall.forTrailName(),
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.watchListTextPadding()
            )
        }
    }
    if (display.isPaused) {
        item {
            Text(
                text = stringResource(
                    if (recording.isAutoPaused) R.string.auto_paused_note else R.string.paused_by_hand_note
                ),
                style = MaterialTheme.typography.bodyExtraSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.watchListTextPadding()
            )
        }
    }
}

private fun ScalingLazyListScope.checkingItems(refusalNote: ScalingLazyListScope.() -> Unit) {
    item { CircularProgressIndicator() }
    refusalNote()
    item {
        Text(
            text = stringResource(R.string.phone_checking),
            textAlign = TextAlign.Center,
            modifier = Modifier.watchListTextPadding()
        )
    }
}

private fun ScalingLazyListScope.messageItems(
    titleRes: Int,
    bodyRes: Int,
    refusalNote: ScalingLazyListScope.() -> Unit
) {
    item { ListHeader { Text(stringResource(titleRes), textAlign = TextAlign.Center) } }
    refusalNote()
    item {
        Text(
            text = stringResource(bodyRes),
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.watchListTextPadding()
        )
    }
}

/**
 * The walk's clock: ticks from the reading's anchor while recording and stands still while paused.
 * The only composable that reads the time.
 */
@Composable
private fun PhoneRecordingClock(
    held: HeldPhoneRecording,
    nowMonotonicMillis: () -> Long,
    modifier: Modifier = Modifier
) {
    RecordingClock(
        sessionKey = held.recording.recordingToken,
        anchorKey = held,
        isRunning = held.clockAnchorMonotonicMillis != null,
        elapsedSecondsNow = { held.elapsedSecondsAt(nowMonotonicMillis()) },
        testTag = WatchTestTags.CLOCK,
        modifier = modifier
    )
}

@Composable
private fun RecordingControls(
    display: WatchPhoneRecordingDisplay.Active,
    onPress: (WatchRecordingAction, String) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = display.primaryAction
    val recordingToken = display.recording.recordingToken
    val enabled = display.acceptsPresses && recordingToken != null
    val primaryDescription = stringResource(
        if (primary == WatchRecordingAction.RESUME) {
            R.string.action_resume_description
        } else {
            R.string.action_pause_description
        }
    )
    val stopDescription = stringResource(R.string.action_stop_description)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        FilledIconButton(
            onClick = { recordingToken?.let { onPress(primary, it) } },
            enabled = enabled,
            modifier = Modifier
                .testTag(WatchTestTags.PRIMARY_BUTTON)
                .semantics { contentDescription = primaryDescription }
        ) {
            if (display.pendingAction == primary) {
                CircularProgressIndicator()
            } else {
                Icon(
                    painter = painterResource(
                        if (primary ==
                            WatchRecordingAction.RESUME
                        ) {
                            R.drawable.ic_play_arrow_24
                        } else {
                            R.drawable.ic_pause_24
                        }
                    ),
                    contentDescription = null
                )
            }
        }
        FilledTonalIconButton(
            onClick = onStop,
            enabled = enabled,
            modifier = Modifier
                .testTag(WatchTestTags.STOP_BUTTON)
                .semantics { contentDescription = stopDescription }
        ) {
            if (display.pendingAction == WatchRecordingAction.STOP) {
                CircularProgressIndicator()
            } else {
                Icon(painter = painterResource(R.drawable.ic_stop_24), contentDescription = null)
            }
        }
    }
}

/** One note per refused press: the same refusal of the next press is a new note, read out again. */
private fun ScalingLazyListScope.refusalItem(wait: WatchCommandWait, onDismiss: () -> Unit) {
    val refusal = wait.refusal ?: return
    item {
        key(wait.refusedCommandId) {
            RefusalNote(
                text = WatchFigureFormatter.refusal(LocalResources.current, refusal),
                onDismiss = onDismiss
            )
        }
    }
}

/**
 * What the phone said when it would not do something. Stays until read: a hiker glancing at a
 * wrist under a sleeve misses a banner that fades. TalkBack reads it out as it appears.
 */
@Composable
private fun RefusalNote(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .watchListTextPadding()
                .testTag(WatchTestTags.REFUSAL)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        OutlinedButton(
            onClick = onDismiss,
            label = { Text(stringResource(R.string.refusal_dismiss)) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun StopConfirmation(visible: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(WatchTestTags.STOP_CONFIRM)
            )
        },
        title = { Text(stringResource(R.string.stop_confirm_title)) },
        text = { Text(stringResource(R.string.stop_confirm_body)) }
    )
}
