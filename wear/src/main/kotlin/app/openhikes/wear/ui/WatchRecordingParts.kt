package app.openhikes.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.Text
import app.openhikes.wear.R
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStartRefusal
import app.openhikes.wear.record.WatchWalkClock

/**
 * A line of small text on the watch's recording screens. [live] lets TalkBack read it as it appears
 * or changes, and again in the same words each time [occurrence] changes.
 */
@Composable
internal fun RecordNote(text: String, tag: String? = null, live: Boolean = false, occurrence: String? = null) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .watchListTextPadding()
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .semantics {
                if (live) {
                    liveRegion = LiveRegionMode.Polite
                    // Compose reports any property that changes, this one too, and TalkBack reads
                    // out a live region that is reported.
                    if (occurrence != null) this[NoteOccurrence] = occurrence
                }
            }
    )
}

private val NoteOccurrence = SemanticsPropertyKey<String>("NoteOccurrence")

/** Why a button of the watch's own hike did nothing, or what went wrong with it. */
@Composable
internal fun RecordDismissibleNote(textRes: Int, onDismiss: () -> Unit) {
    DismissibleNote(text = stringResource(textRes), tag = WatchTestTags.RECORD_REFUSAL, onDismiss = onDismiss)
}

/**
 * Why a button did nothing, or what went wrong. Stays until read: a hiker glancing at a wrist
 * under a sleeve misses a banner that fades. TalkBack reads it out as it appears, and again for a
 * new [occurrence].
 */
@Composable
internal fun DismissibleNote(text: String, tag: String, onDismiss: () -> Unit, occurrence: String? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        RecordNote(text = text, tag = tag, live = true, occurrence = occurrence)
        // As wide as the list: a round text button is too narrow for the word.
        OutlinedButton(
            onClick = onDismiss,
            label = { Text(stringResource(R.string.refusal_dismiss)) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Location is off in the watch's settings, and what to do; read by TalkBack as it appears. */
@Composable
internal fun LocationOffNote() {
    RecordNote(stringResource(R.string.location_off_note), tag = WatchTestTags.LOCATION_OFF_NOTE, live = true)
}

/** Opens the watch's own Location setting, which only the hiker can change. */
@Composable
internal fun LocationSettingsButton(onClick: () -> Unit) {
    Button(
        onClick = onClick,
        label = { Text(stringResource(R.string.location_open_settings)) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(WatchTestTags.LOCATION_SETTINGS)
    )
}

private val WatchStartRefusal.message: Int
    get() = when (this) {
        WatchStartRefusal.PHONE_RECORDING -> R.string.record_refusal_phone_recording
        WatchStartRefusal.CHECKING_PHONE -> R.string.record_refusal_checking_phone
        WatchStartRefusal.NEEDS_LOCATION -> R.string.record_refusal_needs_location
        WatchStartRefusal.LOCATION_OFF -> R.string.location_off_note
        WatchStartRefusal.STORAGE -> R.string.record_refusal_storage
        WatchStartRefusal.SERVICE -> R.string.record_refusal_service
    }

/** What keeps the watch from its location: Android has not allowed it ([needsPermission]), or it [isOff]. */
internal data class LocationBlock(val needsPermission: Boolean, val isOff: Boolean)

/**
 * Why the last Start or Continue did nothing: [refusal], or that precise location is still not
 * allowed ([LocationBlock.needsPermission]). One that Location stopped says so only while it is off
 * ([LocationBlock.isOff]): `true` then, and the setting takes the place of the button that was
 * tapped, until Location is on and it can work.
 */
internal fun ScalingLazyListScope.startRefusalNotes(
    refusal: WatchStartRefusal?,
    location: LocationBlock,
    onDismiss: () -> Unit
): Boolean {
    if (location.needsPermission) {
        item {
            RecordNote(
                stringResource(R.string.record_refusal_needs_location),
                tag = WatchTestTags.RECORD_PERMISSION_NOTE
            )
        }
    }
    val offersSettings = refusal == WatchStartRefusal.LOCATION_OFF && location.isOff && !location.needsPermission
    when (refusal) {
        null -> Unit
        WatchStartRefusal.LOCATION_OFF -> if (offersSettings) item { LocationOffNote() }
        WatchStartRefusal.NEEDS_LOCATION -> if (!location.needsPermission) {
            item { RecordDismissibleNote(refusal.message, onDismiss) }
        }
        else -> item { RecordDismissibleNote(refusal.message, onDismiss) }
    }
    return offersSettings
}

/**
 * What stands in the way of the hike [state] is of, below its buttons: the storage, the service,
 * and precise location or Location itself, with the setting while that is off ([waitsForLocation]).
 * `true` when a note says why the hike is paused.
 */
internal fun ScalingLazyListScope.activeProblemNotes(
    state: WatchRecordingState.Active,
    location: LocationBlock,
    waitsForLocation: Boolean,
    onOpenLocationSettings: () -> Unit
): Boolean {
    if (state.storageFull) {
        // Paused, no position is lost: what waits for space is Resume.
        val note = if (state.isPaused) R.string.record_refusal_storage else R.string.record_storage_full
        item { RecordNote(stringResource(note), tag = WatchTestTags.RECORD_STORAGE_NOTE) }
    }
    if (state.serviceRefused) {
        item { RecordNote(stringResource(R.string.record_paused_service), tag = WatchTestTags.RECORD_SERVICE_NOTE) }
    }
    // Resume was refused precise location: the walk waits for it, and says how, below Stop.
    val permissionRefused = state.isPaused && location.needsPermission
    if (permissionRefused) {
        item {
            RecordNote(
                stringResource(R.string.record_refusal_needs_location),
                tag = WatchTestTags.RECORD_PERMISSION_NOTE
            )
        }
    } else if (waitsForLocation) {
        item { LocationOffNote() }
        item { LocationSettingsButton(onOpenLocationSettings) }
    } else if (state.locationUnavailable) {
        item { RecordNote(stringResource(R.string.record_paused_location), tag = WatchTestTags.RECORD_LOCATION_NOTE) }
    }
    return state.serviceRefused || state.locationUnavailable || permissionRefused
}

/**
 * The walk's clock: counts on from its anchor while recording and stands still while paused. The
 * only composable that reads the time.
 */
@Composable
internal fun WalkClock(walkId: String, clock: WatchWalkClock, nowEpochMillis: () -> Long) {
    RecordingClock(
        sessionKey = walkId,
        anchorKey = clock,
        isRunning = clock.isRunning,
        elapsedSecondsNow = { clock.activeMillisAt(nowEpochMillis()) / MILLIS_PER_SECOND },
        testTag = WatchTestTags.RECORD_CLOCK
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

private const val MILLIS_PER_SECOND = 1000.0
