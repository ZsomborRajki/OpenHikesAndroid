package app.openhikes.wear.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.common.watch.WatchWalkVersion
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStopOutcome
import java.time.ZoneId

/**
 * A hike recorded on this watch alone, from Start to the walk kept for the phone. Stateless:
 * [state] and [waiting] in, [actions] out.
 *
 * The header always says the hike is on this watch, so it is never taken for the phone's. Stop and
 * Discard ask first, because a tap on a wet wrist must not end or lose a walk; Pause and Resume do
 * not. A walk the process lost mid-recording comes back as interrupted, and Start waits until the
 * hiker carries it on, saves it, or discards it. The running clock is read only by its own leaf, and
 * with the wrist down the other figures keep its cadence ([atAmbientCadence]).
 *
 * A kept hike waits for the phone until the phone has answered that it stored it, and only then is
 * it sent ([WaitingWalks.storedIds]). A hike in [WaitingWalks.rejectedIds] says whether the
 * watch could not send it or the phone refused it, here as on the start screen. TalkBack reads
 * the note out each time its words change.
 *
 * A hike that stops counting by itself, or cannot go on, is read out by TalkBack with its reason,
 * wherever the list is scrolled to ([ReadOutWhileScrolledAway]).
 *
 * [isLocationOff] is whether Location is off in the watch's settings now. A Start, Continue or
 * Resume it stopped, and a hike paused as it went off, say so and offer the setting for as long as
 * it is off. Back on, the button that was tapped is there again: nothing starts by itself.
 *
 * [is24Hour] is the watch's clock setting; `null` uses the locale's own clock, for previews that
 * have no system setting to read.
 */
@Composable
fun WatchRecordingScreen(
    state: WatchRecordingState,
    distanceUnit: DistanceUnit,
    waiting: WaitingWalks,
    needsPermission: Boolean,
    actions: WatchRecordingActions,
    modifier: Modifier = Modifier,
    isLocationOff: Boolean = false,
    nowEpochMillis: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
    is24Hour: Boolean? = rememberWatchIs24HourClock(),
    listState: ScalingLazyListState = rememberWatchListState()
) {
    val confirm = rememberRecordConfirmState()
    val locale = LocalResources.current.figureLocale
    val formatTime: (Long) -> String = { epochMillis ->
        WatchFigureFormatter.timeOfDay(epochMillis, nowEpochMillis(), zone, locale, is24Hour)
    }
    val shown = atAmbientCadence(state)
    val location = LocationBlock(needsPermission, isOff = isLocationOff)
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = null,
            modifier = Modifier.fillMaxWidth()
        ) {
            when (shown) {
                WatchRecordingState.Loading -> item { CircularProgressIndicator() }
                is WatchRecordingState.Idle -> idleItems(
                    state = shown,
                    waiting = waiting,
                    location = location,
                    actions = actions,
                    onDiscardRejected = { confirm.askDiscardRejected(waiting) }
                )
                is WatchRecordingState.Active -> activeItems(
                    state = shown,
                    notes = activeHikeNotes(shown, location),
                    distanceUnit = distanceUnit,
                    nowEpochMillis = nowEpochMillis,
                    actions = actions,
                    onStop = confirm::askStop
                )
                is WatchRecordingState.Interrupted -> interruptedItems(
                    state = shown,
                    distanceUnit = distanceUnit,
                    stoppedAt = formatTime(shown.stoppedAtEpochMillis),
                    location = location,
                    actions = actions,
                    onDiscard = confirm::askDiscard
                )
                is WatchRecordingState.Unreadable -> unreadableItems(shown, actions, confirm::askDiscard)
                is WatchRecordingState.Stopped -> stoppedItems(shown.outcome, distanceUnit, waiting, actions)
                is WatchRecordingState.Unsaved -> unsavedItems(shown, distanceUnit, actions, confirm::askDiscard)
            }
        }
        if (shown is WatchRecordingState.Active) {
            ReadOutWhileScrolledAway(activeHikeNotes(shown, location), listState)
        }
    }
    RecordConfirmDialogs(confirm, state, waiting, actions, formatTime)
}

/** The rejected walk captured when the hiker tapped Discard, kept across recreation. */
private data class RejectedDiscardTarget(
    val walkId: String,
    val startedAtEpochMillis: Long?,
    val version: WatchWalkVersion
) {
    fun isCurrentIn(waiting: WaitingWalks): Boolean = waiting.isLoaded &&
        walkId in waiting.waitingIds &&
        waiting.rejectedVersions[walkId] == version &&
        (startedAtEpochMillis == null || waiting.startedAtById[walkId] == startedAtEpochMillis)
}

private class RecordConfirmState(
    initialKind: String?,
    initialRejectedWalkId: String?,
    initialRejectedStartedAt: Long?,
    initialVersion: WatchWalkVersion?,
    private val onKindChange: (String?) -> Unit,
    private val onRejectedWalkIdChange: (String?) -> Unit,
    private val onVersionChange: (WatchWalkVersion?) -> Unit,
    private val onRejectedStartedAtChange: (Long?) -> Unit
) {
    val kind: String? = initialKind
    val rejectedTarget: RejectedDiscardTarget? =
        if (initialKind == CONFIRM_DISCARD_REJECTED && initialRejectedWalkId != null && initialVersion != null) {
            RejectedDiscardTarget(initialRejectedWalkId, initialRejectedStartedAt, initialVersion)
        } else {
            null
        }

    fun askStop() {
        clear()
        onKindChange(CONFIRM_STOP)
    }

    fun askDiscard() {
        clear()
        onKindChange(CONFIRM_DISCARD)
    }

    /**
     * Captures the walk Discard is for: the one whose last discard failed while it stays rejected,
     * so the hiker can try that one again, or else the oldest rejected walk.
     */
    fun askDiscardRejected(waiting: WaitingWalks) {
        val walkId = waiting.discardTarget ?: return
        onKindChange(CONFIRM_DISCARD_REJECTED)
        onVersionChange(waiting.rejectedVersions.getValue(walkId))
        onRejectedWalkIdChange(walkId)
        onRejectedStartedAtChange(waiting.startedAtById[walkId])
    }

    fun clear() {
        onKindChange(null)
        onVersionChange(null)
        onRejectedWalkIdChange(null)
        onRejectedStartedAtChange(null)
    }
}

@Composable
private fun rememberRecordConfirmState(): RecordConfirmState {
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var rejectedWalkId by rememberSaveable { mutableStateOf<String?>(null) }
    var rejectedStartedAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var version by rememberSaveable { mutableStateOf<List<String>?>(null) }
    return RecordConfirmState(
        initialVersion = version?.let { WatchWalkVersion(it[0], it[1]) },
        onVersionChange = { value -> version = value?.let { listOf(it.entryKey, it.digest) } },
        initialKind = kind,
        initialRejectedWalkId = rejectedWalkId,
        initialRejectedStartedAt = rejectedStartedAt,
        onKindChange = { kind = it },
        onRejectedWalkIdChange = { rejectedWalkId = it },
        onRejectedStartedAtChange = { rejectedStartedAt = it }
    )
}

/** The questions the screen asks before an action that ends or loses a walk; [confirm] says which. */
@Composable
private fun RecordConfirmDialogs(
    confirm: RecordConfirmState,
    state: WatchRecordingState,
    waiting: WaitingWalks,
    actions: WatchRecordingActions,
    formatTime: (Long) -> String
) {
    RecordConfirmDialog(
        visible = confirm.kind == CONFIRM_STOP && state is WatchRecordingState.Active,
        title = R.string.stop_confirm_title,
        body = stringResource(R.string.watch_stop_confirm_body),
        confirmTag = WatchTestTags.RECORD_STOP_CONFIRM,
        onConfirm = {
            confirm.clear()
            actions.onStop()
        },
        onDismiss = confirm::clear
    )
    RecordConfirmDialog(
        visible = confirm.kind == CONFIRM_DISCARD && state.isDiscardable,
        title = R.string.record_discard_confirm_title,
        body = stringResource(R.string.record_discard_confirm_body),
        confirmTag = WatchTestTags.RECORD_DISCARD_CONFIRM,
        onConfirm = {
            confirm.clear()
            actions.onDiscard()
        },
        onDismiss = confirm::clear
    )
    DiscardRejectedConfirmDialog(confirm, state, waiting, actions.onDiscardRejected, formatTime)
}

/**
 * Tied to the rejected walk captured on the original tap: if it disappears or is no longer that
 * rejected entry, closes the stale question rather than retargeting another hike. A question
 * restored while the recorder or the queue is still loading stays hidden until both can say.
 */
@Composable
private fun DiscardRejectedConfirmDialog(
    confirm: RecordConfirmState,
    state: WatchRecordingState,
    waiting: WaitingWalks,
    onDiscardRejected: (String, WatchWalkVersion) -> Unit,
    formatTime: (Long) -> String
) {
    val target = confirm.rejectedTarget
    val loading = state is WatchRecordingState.Loading || !waiting.isLoaded
    val targetStillCurrent = state is WatchRecordingState.Idle && target != null && target.isCurrentIn(waiting)
    val stale = confirm.kind == CONFIRM_DISCARD_REJECTED && !loading && !targetStillCurrent
    LaunchedEffect(stale) {
        if (stale) confirm.clear()
    }
    val startedAt = if (targetStillCurrent) {
        target.startedAtEpochMillis ?: waiting.startedAtById[target.walkId]
    } else {
        null
    }
    val body = if (startedAt != null) {
        LocalResources.current.getString(R.string.record_discard_rejected_confirm_body, formatTime(startedAt))
    } else {
        stringResource(R.string.record_discard_confirm_body)
    }
    RecordConfirmDialog(
        visible = targetStillCurrent,
        title = R.string.record_discard_confirm_title,
        body = body,
        confirmTag = WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM,
        dismissTag = WatchTestTags.RECORD_DISCARD_REJECTED_DISMISS,
        onConfirm = {
            confirm.clear()
            if (targetStillCurrent) onDiscardRejected(target.walkId, target.version)
        },
        onDismiss = confirm::clear
    )
}

private val WatchRecordingState.isDiscardable: Boolean
    get() = this is WatchRecordingState.Interrupted ||
        this is WatchRecordingState.Unreadable ||
        this is WatchRecordingState.Unsaved

private fun ScalingLazyListScope.idleItems(
    state: WatchRecordingState.Idle,
    waiting: WaitingWalks,
    location: LocationBlock,
    actions: WatchRecordingActions,
    onDiscardRejected: () -> Unit
) {
    item { Header(R.string.record_home_label) }
    val offersSettings = startRefusalNotes(state.refusal, location, actions.onAcknowledge)
    item {
        if (offersSettings) {
            LocationSettingsButton(actions.onOpenLocationSettings)
        } else {
            val label = when {
                state.isStarting -> R.string.record_starting
                location.needsPermission -> R.string.follow_permission_allow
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
        rejectedWalkItems(waiting, actions, onDiscardRejected)
    }
    item { RecordNote(stringResource(R.string.record_note)) }
}

private fun ScalingLazyListScope.rejectedWalkItems(
    waiting: WaitingWalks,
    actions: WatchRecordingActions,
    onDiscardRejected: () -> Unit
) {
    item {
        val note = if (waiting.discardTarget in waiting.unsendableIds) {
            R.string.record_unsendable
        } else {
            R.string.record_rejected
        }
        RecordNote(stringResource(note), tag = WatchTestTags.RECORD_REJECTED)
    }
    if (waiting.discardFailed) {
        item { RecordDismissibleNote(R.string.record_discard_failed, onDismiss = actions.onAcknowledge) }
    }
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

private fun ScalingLazyListScope.activeItems(
    state: WatchRecordingState.Active,
    notes: ActiveHikeNotes,
    distanceUnit: DistanceUnit,
    nowEpochMillis: () -> Long,
    actions: WatchRecordingActions,
    onStop: () -> Unit
) {
    // As on the phone's hike: the device and state in a short line, the clock and the distance
    // together, then Pause or Resume and Stop, all in view without a scroll on a small round watch
    // at the largest font. The fix search, the climb and the average speed, the trail, and the pause
    // note follow below the fold, so the line at the top is what says that a paused hike waits for
    // Location, for storage, or only for the hiker to walk on.
    item(key = ACTIVE_TITLE_ROW) { ActiveHeader(isPaused = state.isPaused, reason = notes.pausedTitle) }
    item {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            WalkClock(walkId = state.walkId, clock = state.clock, nowEpochMillis = nowEpochMillis)
            Distance(state.distanceMeters, distanceUnit)
        }
    }
    item { WalkControls(state.isPaused, onPause = actions.onPause, onResume = actions.onResume, onStop = onStop) }
    activeProblemRows(notes, actions.onOpenLocationSettings)
    if (!state.isPaused && !state.hasFix) item { RecordNote(stringResource(R.string.follow_finding)) }
    item { ClimbFigure(state.climbMeters, distanceUnit) }
    item { AverageSpeedFigure(state.averageSpeedMps, distanceUnit) }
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
    if (state.isPaused && !notes.saysWhyPaused) {
        val note = if (state.isAutoPaused) R.string.auto_paused_note else R.string.paused_by_hand_note
        item { RecordNote(stringResource(note)) }
    }
}

private fun ScalingLazyListScope.interruptedItems(
    state: WatchRecordingState.Interrupted,
    distanceUnit: DistanceUnit,
    stoppedAt: String,
    location: LocationBlock,
    actions: WatchRecordingActions,
    onDiscard: () -> Unit
) {
    item { Header(R.string.record_interrupted_title) }
    item { Distance(state.distanceMeters, distanceUnit) }
    item { RecordNote(LocalResources.current.getString(R.string.record_interrupted_body, stoppedAt), live = true) }
    val offersSettings = startRefusalNotes(state.refusal, location, actions.onAcknowledge)
    if (state.discardFailed) {
        item {
            RecordDismissibleNote(R.string.record_discard_failed, onDismiss = actions.onAcknowledge)
        }
    }
    item {
        if (offersSettings) {
            LocationSettingsButton(actions.onOpenLocationSettings)
        } else {
            ActionButton(
                label = when {
                    state.isStarting -> R.string.record_starting
                    location.needsPermission -> R.string.follow_permission_allow
                    else -> R.string.record_continue
                },
                onClick = actions.onContinue,
                tag = WatchTestTags.RECORD_CONTINUE,
                enabled = !state.isStarting
            )
        }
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
    item { RecordNote(stringResource(R.string.record_unreadable_body), live = true) }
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
    distanceUnit: DistanceUnit,
    waiting: WaitingWalks,
    actions: WatchRecordingActions
) {
    when (outcome) {
        is WatchStopOutcome.Kept -> {
            item { Header(R.string.record_kept_title) }
            item { Distance(outcome.distanceMeters, distanceUnit) }
            item { KeptHikeNote(outcome.walkId, waiting) }
        }
        WatchStopOutcome.TooShort -> item {
            RecordNote(stringResource(R.string.record_too_short), tag = WatchTestTags.RECORD_STATUS, live = true)
        }
    }
    item { ActionButton(R.string.record_done, actions.onAcknowledge, WatchTestTags.RECORD_DONE) }
}

private fun ScalingLazyListScope.unsavedItems(
    state: WatchRecordingState.Unsaved,
    distanceUnit: DistanceUnit,
    actions: WatchRecordingActions,
    onDiscard: () -> Unit
) {
    item { Header(R.string.record_unsaved_title) }
    item { Distance(state.distanceMeters, distanceUnit) }
    item { RecordNote(stringResource(R.string.record_refusal_storage), live = true) }
    if (state.discardFailed) {
        item {
            RecordDismissibleNote(R.string.record_discard_failed, onDismiss = actions.onAcknowledge)
        }
    }
    item { ActionButton(R.string.record_try_again, actions.onRetrySave, WatchTestTags.RECORD_RETRY) }
    item { ActionButton(R.string.record_discard, onDiscard, WatchTestTags.RECORD_DISCARD, ButtonStyle.OUTLINED) }
}

/**
 * A paused hike that cannot be resumed as things are (Location is off, the storage is full), or that
 * paused itself, gives the [reason] in place of the paused title: the stopped clock and Resume say
 * that it is paused. It takes that title's room, so Resume and Stop stay where they are under a
 * finger as it comes and goes.
 */
@Composable
private fun ActiveHeader(isPaused: Boolean, reason: Int?) {
    when {
        isPaused && reason != null -> Box(contentAlignment = Alignment.Center) {
            Header(R.string.watch_paused_title, Modifier.alpha(0f).clearAndSetSemantics {})
            Header(reason, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        isPaused -> Header(R.string.watch_paused_title)
        else -> Header(R.string.record_on_this_watch)
    }
}

@Composable
private fun Header(textRes: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.titleSmall,
        textAlign = TextAlign.Center,
        modifier = modifier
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
