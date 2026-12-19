package app.openhikes.wear.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStartRefusal
import app.openhikes.wear.record.WatchStopOutcome
import java.time.ZoneId

/**
 * A hike recorded on this watch alone, from Start to the walk kept for the phone. Stateless:
 * [state] and [waiting] in, [actions] out.
 *
 * The header always says the hike is on this watch, so it is never taken for the phone's. Stop and
 * Discard ask first, because a tap on a wet wrist must not end or lose a walk; Pause and Resume do
 * not. A walk the process lost mid-recording comes back as interrupted, and Start waits until the
 * hiker carries it on, saves it, or discards it. The running clock is read only by its own leaf.
 */
@Composable
fun WatchRecordingScreen(
    state: WatchRecordingState,
    waiting: WaitingWalks,
    needsPermission: Boolean,
    actions: WatchRecordingActions,
    modifier: Modifier = Modifier,
    nowEpochMillis: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault()
) {
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberWatchListState()
    val askDiscard = { confirming = CONFIRM_DISCARD }
    val locale = LocalResources.current.figureLocale
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = null,
            modifier = Modifier.fillMaxWidth()
        ) {
            when (state) {
                WatchRecordingState.Loading -> item { CircularProgressIndicator() }
                is WatchRecordingState.Idle -> idleItems(
                    state = state,
                    waiting = waiting,
                    needsPermission = needsPermission,
                    actions = actions,
                    onDiscardRejected = { confirming = CONFIRM_DISCARD_REJECTED }
                )
                is WatchRecordingState.Active -> activeItems(
                    state = state,
                    needsPermission = needsPermission,
                    nowEpochMillis = nowEpochMillis,
                    actions = actions,
                    onStop = { confirming = CONFIRM_STOP }
                )
                is WatchRecordingState.Interrupted -> interruptedItems(
                    state = state,
                    stoppedAt = WatchFigureFormatter.timeOfDay(
                        epochMillis = state.stoppedAtEpochMillis,
                        nowEpochMillis = nowEpochMillis(),
                        zone = zone,
                        locale = locale
                    ),
                    needsPermission = needsPermission,
                    actions = actions,
                    onDiscard = askDiscard
                )
                is WatchRecordingState.Unreadable -> unreadableItems(state, actions, askDiscard)
                is WatchRecordingState.Stopped -> stoppedItems(state.outcome, waiting, actions)
                is WatchRecordingState.Unsaved -> unsavedItems(state, actions, askDiscard)
            }
        }
    }
    RecordConfirmDialogs(confirming, state, waiting, actions, onClose = { confirming = null })
}

/** The questions the screen asks before an action that ends or loses a walk; [confirming] says which. */
@Composable
private fun RecordConfirmDialogs(
    confirming: String?,
    state: WatchRecordingState,
    waiting: WaitingWalks,
    actions: WatchRecordingActions,
    onClose: () -> Unit
) {
    RecordConfirmDialog(
        visible = confirming == CONFIRM_STOP && state is WatchRecordingState.Active,
        title = R.string.stop_confirm_title,
        body = R.string.watch_stop_confirm_body,
        confirmTag = WatchTestTags.RECORD_STOP_CONFIRM,
        onConfirm = {
            onClose()
            actions.onStop()
        },
        onDismiss = onClose
    )
    RecordConfirmDialog(
        visible = confirming == CONFIRM_DISCARD && state.isDiscardable,
        title = R.string.record_discard_confirm_title,
        body = R.string.record_discard_confirm_body,
        confirmTag = WatchTestTags.RECORD_DISCARD_CONFIRM,
        onConfirm = {
            onClose()
            actions.onDiscard()
        },
        onDismiss = onClose
    )
    // The oldest walk the phone rejected; the next one, if any, is offered after it is gone.
    val rejected = waiting.waitingIds.firstOrNull { it in waiting.rejectedIds }
    RecordConfirmDialog(
        visible = confirming == CONFIRM_DISCARD_REJECTED && state is WatchRecordingState.Idle && rejected != null,
        title = R.string.record_discard_confirm_title,
        body = R.string.record_discard_confirm_body,
        confirmTag = WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM,
        onConfirm = {
            onClose()
            rejected?.let(actions.onDiscardRejected)
        },
        onDismiss = onClose
    )
}

private val WatchRecordingState.isDiscardable: Boolean
    get() = this is WatchRecordingState.Interrupted ||
        this is WatchRecordingState.Unreadable ||
        this is WatchRecordingState.Unsaved

private val WatchStartRefusal.message: Int
    get() = when (this) {
        WatchStartRefusal.PHONE_RECORDING -> R.string.record_refusal_phone_recording
        WatchStartRefusal.CHECKING_PHONE -> R.string.record_refusal_checking_phone
        WatchStartRefusal.NEEDS_LOCATION -> R.string.record_refusal_needs_location
        WatchStartRefusal.STORAGE -> R.string.record_refusal_storage
        WatchStartRefusal.SERVICE -> R.string.record_refusal_service
    }

private fun ScalingLazyListScope.idleItems(
    state: WatchRecordingState.Idle,
    waiting: WaitingWalks,
    needsPermission: Boolean,
    actions: WatchRecordingActions,
    onDiscardRejected: () -> Unit
) {
    item { Header(R.string.record_home_label) }
    if (needsPermission) {
        item {
            RecordNote(
                stringResource(R.string.record_refusal_needs_location),
                tag = WatchTestTags.RECORD_PERMISSION_NOTE
            )
        }
    }
    val refusal = state.refusal?.takeUnless { needsPermission && it == WatchStartRefusal.NEEDS_LOCATION }
    if (refusal != null) {
        item { RecordDismissibleNote(refusal.message, onDismiss = actions.onAcknowledge) }
    }
    item {
        val label = when {
            state.isStarting -> R.string.record_starting
            needsPermission -> R.string.follow_permission_allow
            else -> R.string.record_start
        }
        Button(
            onClick = actions.onStart,
            enabled = !state.isStarting,
            icon = { Icon(painterResource(R.drawable.ic_play_arrow_24), contentDescription = null) },
            label = { Text(stringResource(label)) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(WatchTestTags.RECORD_START)
        )
    }
    if (waiting.waitingIds.isNotEmpty()) {
        item {
            val count = waiting.waitingIds.size
            RecordNote(
                text = pluralStringResource(R.plurals.record_waiting, count, count),
                tag = WatchTestTags.RECORD_WAITING
            )
        }
    }
    if (waiting.rejectedIds.isNotEmpty()) {
        item { RecordNote(stringResource(R.string.record_rejected), tag = WatchTestTags.RECORD_REJECTED) }
        item {
            ActionButton(
                R.string.record_try_again,
                actions.onRetryRejected,
                WatchTestTags.RECORD_RETRY_REJECTED,
                ButtonStyle.TONAL
            )
        }
        item {
            ActionButton(
                R.string.record_discard,
                onDiscardRejected,
                WatchTestTags.RECORD_DISCARD_REJECTED,
                ButtonStyle.OUTLINED
            )
        }
    }
    item { RecordNote(stringResource(R.string.record_note)) }
}

private fun ScalingLazyListScope.activeItems(
    state: WatchRecordingState.Active,
    needsPermission: Boolean,
    nowEpochMillis: () -> Long,
    actions: WatchRecordingActions,
    onStop: () -> Unit
) {
    // As on the phone's hike: the device and state in a short line, the clock and the distance
    // together, then Pause or Resume and Stop, all in view without a scroll on a small round watch
    // at the largest font. The fix search, the trail, and the pause note follow below the fold.
    item { Header(if (state.isPaused) R.string.watch_paused_title else R.string.record_on_this_watch) }
    item {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            WalkClock(clock = state.clock, nowEpochMillis = nowEpochMillis)
            Distance(state.distanceMeters, state.distanceUnit)
        }
    }
    item { WalkControls(state.isPaused, onPause = actions.onPause, onResume = actions.onResume, onStop = onStop) }
    if (state.storageFull) {
        item { RecordNote(stringResource(R.string.record_storage_full), tag = WatchTestTags.RECORD_STORAGE_NOTE) }
    }
    if (state.serviceRefused) {
        item { RecordNote(stringResource(R.string.record_paused_service), tag = WatchTestTags.RECORD_SERVICE_NOTE) }
    }
    // Resume was refused precise location: the walk waits for it, and says how, below Stop.
    val permissionRefused = state.isPaused && needsPermission
    val saysWhyPaused = state.serviceRefused || state.locationUnavailable || permissionRefused
    if (permissionRefused) {
        item {
            RecordNote(
                stringResource(R.string.record_refusal_needs_location),
                tag = WatchTestTags.RECORD_PERMISSION_NOTE
            )
        }
    } else if (state.locationUnavailable) {
        item { RecordNote(stringResource(R.string.record_paused_location), tag = WatchTestTags.RECORD_LOCATION_NOTE) }
    }
    if (!state.isPaused && !state.hasFix) item { RecordNote(stringResource(R.string.follow_finding)) }
    state.trailName?.let { trail ->
        item {
            Text(
                text = trail,
                style = MaterialTheme.typography.bodySmall.forTrailName(),
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.watchListTextPadding()
            )
        }
    }
    if (state.isPaused && !saysWhyPaused) {
        item { RecordNote(stringResource(R.string.paused_by_hand_note)) }
    }
}

private fun ScalingLazyListScope.interruptedItems(
    state: WatchRecordingState.Interrupted,
    stoppedAt: String,
    needsPermission: Boolean,
    actions: WatchRecordingActions,
    onDiscard: () -> Unit
) {
    item { Header(R.string.record_interrupted_title) }
    item { Distance(state.distanceMeters, state.distanceUnit) }
    item { RecordNote(LocalResources.current.getString(R.string.record_interrupted_body, stoppedAt)) }
    if (needsPermission) {
        item {
            RecordNote(
                stringResource(R.string.record_refusal_needs_location),
                tag = WatchTestTags.RECORD_PERMISSION_NOTE
            )
        }
    }
    val refusal = state.refusal?.takeUnless { needsPermission && it == WatchStartRefusal.NEEDS_LOCATION }
    if (refusal != null) item { RecordDismissibleNote(refusal.message, onDismiss = actions.onAcknowledge) }
    if (state.discardFailed) {
        item {
            RecordDismissibleNote(R.string.record_discard_failed, onDismiss = actions.onAcknowledge)
        }
    }
    item {
        ActionButton(
            label = when {
                state.isStarting -> R.string.record_starting
                needsPermission -> R.string.follow_permission_allow
                else -> R.string.record_continue
            },
            onClick = actions.onContinue,
            tag = WatchTestTags.RECORD_CONTINUE,
            enabled = !state.isStarting
        )
    }
    item { ActionButton(R.string.record_save, actions.onSaveInterrupted, WatchTestTags.RECORD_SAVE, ButtonStyle.TONAL) }
    item { ActionButton(R.string.record_discard, onDiscard, WatchTestTags.RECORD_DISCARD, ButtonStyle.OUTLINED) }
}

private fun ScalingLazyListScope.unreadableItems(
    state: WatchRecordingState.Unreadable,
    actions: WatchRecordingActions,
    onDiscard: () -> Unit
) {
    item { Header(R.string.record_interrupted_title) }
    item { RecordNote(stringResource(R.string.record_unreadable_body)) }
    if (state.discardFailed) {
        item {
            RecordDismissibleNote(R.string.record_discard_failed, onDismiss = actions.onAcknowledge)
        }
    }
    item { ActionButton(R.string.record_try_again, actions.onRetryRead, WatchTestTags.RECORD_RETRY) }
    item { ActionButton(R.string.record_discard, onDiscard, WatchTestTags.RECORD_DISCARD, ButtonStyle.OUTLINED) }
}

private fun ScalingLazyListScope.stoppedItems(
    outcome: WatchStopOutcome,
    waiting: WaitingWalks,
    actions: WatchRecordingActions
) {
    when (outcome) {
        is WatchStopOutcome.Kept -> {
            item { Header(R.string.record_kept_title) }
            item { Distance(outcome.distanceMeters, outcome.distanceUnit) }
            item {
                val sent = waiting.isLoaded && outcome.walkId !in waiting.waitingIds
                RecordNote(
                    text = stringResource(if (sent) R.string.record_kept_sent else R.string.record_kept_waiting),
                    tag = WatchTestTags.RECORD_STATUS,
                    live = true
                )
            }
        }
        WatchStopOutcome.TooShort -> item {
            RecordNote(stringResource(R.string.record_too_short), tag = WatchTestTags.RECORD_STATUS)
        }
    }
    item { ActionButton(R.string.record_done, actions.onAcknowledge, WatchTestTags.RECORD_DONE) }
}

private fun ScalingLazyListScope.unsavedItems(
    state: WatchRecordingState.Unsaved,
    actions: WatchRecordingActions,
    onDiscard: () -> Unit
) {
    item { Header(R.string.record_unsaved_title) }
    item { Distance(state.distanceMeters, state.distanceUnit) }
    item { RecordNote(stringResource(R.string.record_refusal_storage)) }
    if (state.discardFailed) {
        item {
            RecordDismissibleNote(R.string.record_discard_failed, onDismiss = actions.onAcknowledge)
        }
    }
    item { ActionButton(R.string.record_try_again, actions.onRetrySave, WatchTestTags.RECORD_RETRY) }
    item { ActionButton(R.string.record_discard, onDiscard, WatchTestTags.RECORD_DISCARD, ButtonStyle.OUTLINED) }
}

@Composable
private fun Header(textRes: Int) {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.titleSmall,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .watchListTextPadding()
            .semantics { heading() }
    )
}

@Composable
private fun Distance(meters: Double, unit: DistanceUnit) {
    Text(
        text = WatchFigureFormatter.distance(LocalResources.current, meters, unit),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag(WatchTestTags.RECORD_DISTANCE)
    )
}

private enum class ButtonStyle { FILLED, TONAL, OUTLINED }

@Composable
private fun ActionButton(
    label: Int,
    onClick: () -> Unit,
    tag: String,
    style: ButtonStyle = ButtonStyle.FILLED,
    enabled: Boolean = true
) {
    val modifier = Modifier
        .fillMaxWidth()
        .testTag(tag)
    val text: @Composable RowScope.() -> Unit = { Text(stringResource(label)) }
    when (style) {
        ButtonStyle.FILLED -> Button(onClick = onClick, label = text, modifier = modifier, enabled = enabled)
        ButtonStyle.TONAL -> FilledTonalButton(onClick = onClick, label = text, modifier = modifier, enabled = enabled)
        ButtonStyle.OUTLINED -> OutlinedButton(onClick = onClick, label = text, modifier = modifier, enabled = enabled)
    }
}

private const val CONFIRM_STOP = "stop"
private const val CONFIRM_DISCARD = "discard"
private const val CONFIRM_DISCARD_REJECTED = "discard_rejected"
