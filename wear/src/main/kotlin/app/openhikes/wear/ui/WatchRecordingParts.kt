package app.openhikes.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import app.openhikes.wear.record.WatchWalkClock
import kotlinx.coroutines.delay

/** A line of small text on the watch's recording screen; [live] lets TalkBack read it as it changes. */
@Composable
internal fun RecordNote(text: String, tag: String? = null, live: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .watchListTextPadding()
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .semantics { if (live) liveRegion = LiveRegionMode.Polite }
    )
}

/**
 * Why a button did nothing, or what went wrong. Stays until read: a hiker glancing at a wrist
 * under a sleeve misses a banner that fades.
 */
@Composable
internal fun RecordDismissibleNote(textRes: Int, onDismiss: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        RecordNote(text = stringResource(textRes), tag = WatchTestTags.RECORD_REFUSAL, live = true)
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.refusal_dismiss)) }
    }
}

/**
 * The walk's clock: counts on from its anchor while recording and stands still while paused. The
 * only composable that reads the time.
 */
@Composable
internal fun WalkClock(clock: WatchWalkClock, nowEpochMillis: () -> Long) {
    val activeMillis by produceState(initialValue = clock.activeMillisAt(nowEpochMillis()), clock) {
        value = clock.activeMillisAt(nowEpochMillis())
        while (clock.isRunning) {
            delay(WALK_CLOCK_TICK_MILLIS)
            value = clock.activeMillisAt(nowEpochMillis())
        }
    }
    val label = stringResource(R.string.time_hiking)
    val reading = WatchFigureFormatter.clock(activeMillis / MILLIS_PER_SECOND, LocalResources.current.figureLocale)
    Text(
        text = reading,
        style = MaterialTheme.typography.numeralSmall,
        modifier = Modifier
            .testTag(WatchTestTags.RECORD_CLOCK)
            .semantics { contentDescription = "$label $reading" }
    )
}

/** Pause or Resume, and Stop, each named for this watch so TalkBack never sends a hiker to the phone. */
@Composable
internal fun WalkControls(isPaused: Boolean, onPause: () -> Unit, onResume: () -> Unit, onStop: () -> Unit) {
    val primaryDescription = stringResource(
        if (isPaused) R.string.watch_action_resume_description else R.string.watch_action_pause_description
    )
    val stopDescription = stringResource(R.string.watch_action_stop_description)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledIconButton(
            onClick = if (isPaused) onResume else onPause,
            modifier = Modifier
                .testTag(WatchTestTags.RECORD_PRIMARY)
                .semantics { contentDescription = primaryDescription }
        ) {
            Icon(
                painter = painterResource(if (isPaused) R.drawable.ic_play_arrow_24 else R.drawable.ic_pause_24),
                contentDescription = null
            )
        }
        FilledTonalIconButton(
            onClick = onStop,
            modifier = Modifier
                .testTag(WatchTestTags.RECORD_STOP)
                .semantics { contentDescription = stopDescription }
        ) {
            Icon(painter = painterResource(R.drawable.ic_stop_24), contentDescription = null)
        }
    }
}

/** The question asked before a walk is stopped or discarded. */
@Composable
internal fun RecordConfirmDialog(
    visible: Boolean,
    title: Int,
    body: String,
    confirmTag: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissTag: String? = null
) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(onClick = onConfirm, modifier = Modifier.testTag(confirmTag))
        },
        dismissButton = {
            AlertDialogDefaults.DismissButton(
                onClick = onDismiss,
                modifier = if (dismissTag != null) Modifier.testTag(dismissTag) else Modifier
            )
        },
        title = { Text(stringResource(title)) },
        text = { Text(body) }
    )
}

private const val WALK_CLOCK_TICK_MILLIS = 1_000L
private const val MILLIS_PER_SECOND = 1000.0
