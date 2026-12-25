package app.openhikes.wear.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import app.openhikes.wear.R
import app.openhikes.wear.record.WatchRecordingState
import kotlin.math.abs
import kotlinx.coroutines.flow.first

/** The key of the row at the top of the hike under way, which says whether it records. */
internal const val ACTIVE_TITLE_ROW = "title"

/** A note that TalkBack reads out as it comes, for the row of the list with the key [row]. */
internal data class ReadOutNote(val row: String, @StringRes val text: Int)

/**
 * What the hike under way says of itself besides its figures: why it stands still, or does not count.
 *
 * [pausedTitle] takes the place of the paused title, and [problems] stand below the buttons, each in
 * a row whose key is its test tag. While it [waitsForLocation], the setting follows them.
 */
internal data class ActiveHikeNotes(
    @StringRes val pausedTitle: Int?,
    val problems: List<ReadOutNote>,
    val occurrence: String,
    val waitsForLocation: Boolean
) {
    /** Whether a problem is why the hike is paused: a full storage pauses nothing. */
    val saysWhyPaused: Boolean
        get() = problems.any { it.row != WatchTestTags.RECORD_STORAGE_NOTE }

    /**
     * What TalkBack is told although the list has it scrolled away. A hike that paused itself says so
     * in its title alone.
     */
    val readOut: List<ReadOutNote>
        get() = if (pausedTitle == R.string.watch_auto_paused_title) {
            problems + ReadOutNote(ACTIVE_TITLE_ROW, R.string.auto_paused_note)
        } else {
            problems
        }
}

/** The notes of the hike [state] is of, with [location] as it is now. */
internal fun activeHikeNotes(state: WatchRecordingState.Active, location: LocationBlock): ActiveHikeNotes {
    val waitsForLocation = state.isPaused && state.locationUnavailable && location.isOff && !location.needsPermission
    return ActiveHikeNotes(
        pausedTitle = when {
            !state.isPaused -> null
            waitsForLocation -> R.string.location_off_title
            state.storageFull -> R.string.record_paused_storage_title
            state.isAutoPaused -> R.string.watch_auto_paused_title
            else -> null
        },
        occurrence = state.resumeAttempt.toString(),
        problems = activeProblems(state, location, waitsForLocation),
        waitsForLocation = waitsForLocation
    )
}

/** What stands in the way of the hike: the storage, the service, and precise location or Location itself. */
private fun activeProblems(
    state: WatchRecordingState.Active,
    location: LocationBlock,
    waitsForLocation: Boolean
): List<ReadOutNote> = buildList {
    if (state.storageFull) {
        // Paused, no position is lost: what waits for space is Resume.
        val note = if (state.isPaused) R.string.record_refusal_storage else R.string.record_storage_full
        add(ReadOutNote(WatchTestTags.RECORD_STORAGE_NOTE, note))
    }
    if (state.serviceRefused) add(ReadOutNote(WatchTestTags.RECORD_SERVICE_NOTE, R.string.record_paused_service))
    when {
        // Resume was refused precise location: the walk waits for it, and says how, below Stop.
        state.isPaused && location.needsPermission ->
            add(ReadOutNote(WatchTestTags.RECORD_PERMISSION_NOTE, R.string.record_refusal_needs_location))
        waitsForLocation -> add(ReadOutNote(WatchTestTags.LOCATION_OFF_NOTE, R.string.location_off_note))
        state.locationUnavailable ->
            add(ReadOutNote(WatchTestTags.RECORD_LOCATION_NOTE, R.string.record_paused_location))
    }
}

/**
 * The rows of [notes]' problems, and the setting while Location is off. Each has a key, so that one
 * that comes or goes above another does not make that one a new note, which TalkBack reads out again.
 */
internal fun ScalingLazyListScope.activeProblemRows(notes: ActiveHikeNotes, onOpenLocationSettings: () -> Unit) {
    notes.problems.forEach { note ->
        item(key = note.row) {
            RecordNote(stringResource(note.text), tag = note.row, live = true, occurrence = notes.occurrence)
        }
    }
    if (notes.waitsForLocation) {
        item(key = WatchTestTags.LOCATION_SETTINGS) { LocationSettingsButton(onOpenLocationSettings) }
    }
}

/**
 * Has TalkBack read out those of [notes] that come while [listState]'s list has their row scrolled
 * away: a lazy list has no node for such a row, so the row itself cannot be. The notes stand below
 * Pause and Stop, on a small watch below the edge of the screen, and bringing one into view would
 * move those buttons from under a finger. Nothing is drawn, and nothing moves.
 *
 * It must be put in after the list: Compose tells TalkBack of no node that another one covers.
 */
@Composable
internal fun BoxScope.ReadOutWhileScrolledAway(notes: ActiveHikeNotes, listState: ScalingLazyListState) {
    notes.readOut.forEachIndexed { index, note ->
        key(note) {
            val text = stringResource(note.text)
            val standsInForRow by produceState(initialValue = false, note, listState) {
                // The list lays out its rows after the composition that brings the note.
                withFrameNanos {}
                snapshotFlow { listState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
                value = !listState.isOnScreen(note.row)
                // Once in view the row speaks for itself, and nothing is repeated as it is scrolled away again.
                snapshotFlow { listState.isOnScreen(note.row) }.first { it }
                value = false
            }
            Spacer(
                Modifier
                    .align(Alignment.BottomCenter)
                    // Even a silent node would hide one beneath it from TalkBack.
                    .offset(x = index.dp)
                    .size(1.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        if (standsInForRow) {
                            contentDescription = text
                            this[NoteOccurrence] = notes.occurrence
                        }
                    }
            )
        }
    }
}

/** Whether TalkBack has a node for the words of the row with the key [row], where the list has it now. */
private fun ScalingLazyListState.isOnScreen(row: String): Boolean {
    val shown = layoutInfo.visibleItemsInfo.firstOrNull { it.key == row } ?: return false
    // A note fills its row, so any of it will do. The title stands in the middle of the room that a
    // longer one takes: with that middle cut off, it can be gone with some of its row still there.
    val reach = if (row == ACTIVE_TITLE_ROW) 0 else shown.size / 2
    // The offset is from the middle of the screen to the middle of the row.
    return abs(shown.offset) < layoutInfo.viewportSize.height / 2 + reach
}
