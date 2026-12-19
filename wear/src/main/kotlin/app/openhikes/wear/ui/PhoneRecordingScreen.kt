package app.openhikes.wear.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import kotlinx.coroutines.delay

/**
 * The phone's hike on the wrist. Stateless: [state] in, presses out.
 *
 * Reads the held reading and the waiting press; the running clock is read only by its own leaf.
 * Stop asks first, because a tap on a wet wrist must not end a walk, and stays tied to the
 * displayed recording's token. Pause and Resume carry the displayed recording's token without
 * asking first.
 */
@Composable
fun PhoneRecordingScreen(
    state: WatchPhoneLinkState,
    onPress: (WatchRecordingAction, String?) -> Unit,
    onAcknowledgeRefusal: () -> Unit,
    modifier: Modifier = Modifier,
    nowMonotonicMillis: () -> Long = SystemClock::elapsedRealtime
) {
    val stopConfirmation = rememberStopConfirmation(state.display)
    val listState = rememberWatchListState()
    val resources = LocalResources.current
    val refusal = state.wait.refusal?.let { WatchFigureFormatter.refusal(resources, it) }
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
                    onStop = { stopConfirmation.askFor(display) }
                )
                WatchPhoneRecordingDisplay.Checking -> checkingItems()
                WatchPhoneRecordingDisplay.OutOfReach ->
                    messageItems(R.string.phone_out_of_reach_title, R.string.phone_out_of_reach_body)
                WatchPhoneRecordingDisplay.NotRecording ->
                    messageItems(R.string.phone_not_recording_title, R.string.phone_not_recording_body)
            }
            if (refusal != null) {
                item { RefusalNote(text = refusal, onDismiss = onAcknowledgeRefusal) }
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
 * Ties the Stop confirmation question to the recording the hiker tapped Stop on: keyed by its
 * recording token across recompositions and activity recreation, and cleared on replacement, loss,
 * or expiry so an obsolete question is dismissed and never reopens for another recording.
 */
@Composable
private fun rememberStopConfirmation(display: WatchPhoneRecordingDisplay): StopConfirmationState {
    val active = display as? WatchPhoneRecordingDisplay.Active
    val activeToken = active?.recording?.recordingToken
    val activeHeld = active?.held
    val confirmingToken = rememberSaveable { mutableStateOf<String?>(null) }
    val confirmingTokenlessHeld = remember { mutableStateOf<HeldPhoneRecording?>(null) }
    val targetToken = confirmingToken.value?.takeIf { active != null && it == activeToken }
    val targetTokenlessHeld =
        confirmingTokenlessHeld.value?.takeIf { active != null && activeToken == null && it == activeHeld }
    if (confirmingToken.value != null && targetToken == null) {
        SideEffect { confirmingToken.value = null }
    }
    if (confirmingTokenlessHeld.value != null && targetTokenlessHeld == null) {
        SideEffect { confirmingTokenlessHeld.value = null }
    }
    return StopConfirmationState(
        visible = targetToken != null || targetTokenlessHeld != null,
        targetToken = targetToken,
        targetTokenlessHeld = targetTokenlessHeld,
        confirmingToken = confirmingToken,
        confirmingTokenlessHeld = confirmingTokenlessHeld
    )
}

private class StopConfirmationState(
    val visible: Boolean,
    private val targetToken: String?,
    private val targetTokenlessHeld: HeldPhoneRecording?,
    private val confirmingToken: MutableState<String?>,
    private val confirmingTokenlessHeld: MutableState<HeldPhoneRecording?>
) {
    fun askFor(display: WatchPhoneRecordingDisplay.Active) {
        val token = display.recording.recordingToken
        if (token != null) {
            confirmingToken.value = token
            confirmingTokenlessHeld.value = null
        } else {
            confirmingToken.value = null
            confirmingTokenlessHeld.value = display.held
        }
    }

    fun confirm(onConfirm: (String?) -> Unit) {
        when {
            targetToken != null && confirmingToken.value == targetToken -> {
                confirmingToken.value = null
                onConfirm(targetToken)
            }
            targetTokenlessHeld != null && confirmingTokenlessHeld.value == targetTokenlessHeld -> {
                confirmingTokenlessHeld.value = null
                onConfirm(null)
            }
        }
    }

    fun dismiss() {
        confirmingToken.value = null
        confirmingTokenlessHeld.value = null
    }
}

private fun ScalingLazyListScope.activeItems(
    display: WatchPhoneRecordingDisplay.Active,
    nowMonotonicMillis: () -> Long,
    onPress: (WatchRecordingAction, String?) -> Unit,
    onStop: () -> Unit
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

private fun ScalingLazyListScope.checkingItems() {
    item { CircularProgressIndicator() }
    item {
        Text(
            text = stringResource(R.string.phone_checking),
            textAlign = TextAlign.Center,
            modifier = Modifier.watchListTextPadding()
        )
    }
}

private fun ScalingLazyListScope.messageItems(titleRes: Int, bodyRes: Int) {
    item { ListHeader { Text(stringResource(titleRes), textAlign = TextAlign.Center) } }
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
    val elapsedSeconds by produceState(initialValue = held.elapsedSecondsAt(nowMonotonicMillis()), held) {
        value = held.elapsedSecondsAt(nowMonotonicMillis())
        while (held.clockAnchorMonotonicMillis != null) {
            delay(CLOCK_TICK_MILLIS)
            value = held.elapsedSecondsAt(nowMonotonicMillis())
        }
    }
    val label = stringResource(R.string.time_hiking)
    val reading = WatchFigureFormatter.clock(elapsedSeconds, LocalResources.current.figureLocale)
    Text(
        text = reading,
        style = MaterialTheme.typography.numeralSmall,
        modifier = modifier
            .testTag(WatchTestTags.CLOCK)
            .semantics { contentDescription = "$label $reading" }
    )
}

@Composable
private fun RecordingControls(
    display: WatchPhoneRecordingDisplay.Active,
    onPress: (WatchRecordingAction, String?) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = display.primaryAction
    val recordingToken = display.recording.recordingToken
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
            onClick = { onPress(primary, recordingToken) },
            enabled = display.acceptsPresses,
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
            enabled = display.acceptsPresses,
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

/**
 * What the phone said when it would not do something. Stays until read: a hiker glancing at a
 * wrist under a sleeve misses a banner that fades.
 */
@Composable
private fun RefusalNote(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .watchListTextPadding()
                .testTag(WatchTestTags.REFUSAL)
        )
        TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.refusal_dismiss))
        }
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

private const val CLOCK_TICK_MILLIS = 1_000L
