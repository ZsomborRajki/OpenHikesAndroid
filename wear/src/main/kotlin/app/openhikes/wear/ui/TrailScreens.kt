package app.openhikes.wear.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.LocalTextStyle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchFollowStatus
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.wear.R
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import app.openhikes.wear.record.WatchRecordingState

/**
 * The watch app's first screen: the hike this watch records, the phone's hike, the trail being
 * followed, and the trails sent from the phone.
 *
 * A recording outranks a trail followed on the watch, so it comes first while it runs; the
 * watch's own comes before the phone's, since only the watch can stop it. Otherwise the follow
 * comes first, then recording a hike here, then the phone's.
 *
 * A watch with no storage left ([isStorageFull]) says so above them all but its own hike, whose
 * screen says what that means for it.
 */
@Composable
fun WatchHomeScreen(
    watch: WatchRecordingState,
    waitingCount: Int,
    phone: WatchPhoneRecordingDisplay,
    trails: List<WatchTrail>?,
    following: TrailFollowState?,
    distanceUnit: DistanceUnit,
    onOpenRecord: () -> Unit,
    onOpenPhone: () -> Unit,
    onOpenFollow: () -> Unit,
    onOpenTrail: (String) -> Unit,
    modifier: Modifier = Modifier,
    isStorageFull: Boolean = false
) {
    // The home list has no title, so it opens with its first button in the middle of the screen,
    // clear of the time and the curve, rather than at its top.
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val phoneRecords = phone is WatchPhoneRecordingDisplay.Active
    val watchBusy = watch.needsTheHiker
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = AutoCenteringParams(itemIndex = 0),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (watchBusy) item { RecordHikeButton(watch, waitingCount, distanceUnit, onOpenRecord) }
            if (isStorageFull) {
                item {
                    RecordNote(
                        stringResource(R.string.record_refusal_storage),
                        tag = WatchTestTags.HOME_STORAGE_NOTE,
                        live = true
                    )
                }
            }
            if (phoneRecords) item { PhoneHikeButton(phone, onOpenPhone) }
            if (following != null) item { FollowingButton(following, distanceUnit, onOpenFollow) }
            if (!watchBusy) item { RecordHikeButton(watch, waitingCount, distanceUnit, onOpenRecord) }
            if (!phoneRecords) item { PhoneHikeButton(phone, onOpenPhone) }
            trailItems(trails, followingHikeId = following?.hikeId, distanceUnit, onOpenTrail)
        }
    }
}

private fun ScalingLazyListScope.trailItems(
    trails: List<WatchTrail>?,
    followingHikeId: String?,
    distanceUnit: DistanceUnit,
    onOpenTrail: (String) -> Unit
) {
    item {
        ListHeader(modifier = Modifier.semantics { heading() }) {
            Text(stringResource(R.string.trails_header), textAlign = TextAlign.Center)
        }
    }
    when {
        trails == null -> Unit
        trails.isEmpty() -> item {
            Text(
                text = stringResource(R.string.trails_empty),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .watchListTextPadding()
                    .testTag(WatchTestTags.TRAILS_EMPTY)
            )
        }
        else -> items(trails, key = { it.hikeId }) { trail ->
            FilledTonalButton(
                onClick = { onOpenTrail(trail.hikeId) },
                label = { Text(trail.title, style = LocalTextStyle.current.forTrailName()) },
                secondaryLabel = {
                    if (trail.hikeId == followingHikeId) {
                        Text(stringResource(R.string.following_label))
                    } else {
                        DistanceText(trail.lengthMeters, distanceUnit)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WatchTestTags.trailRow(trail.hikeId))
            )
        }
    }
}

@Composable
private fun PhoneHikeButton(phone: WatchPhoneRecordingDisplay, onClick: () -> Unit) {
    val status = stringResource(
        when (phone) {
            is WatchPhoneRecordingDisplay.Active ->
                if (phone.isPaused) R.string.phone_paused_title else R.string.phone_recording_title
            WatchPhoneRecordingDisplay.Checking -> R.string.phone_checking
            WatchPhoneRecordingDisplay.OutOfReach -> R.string.phone_out_of_reach_title
            WatchPhoneRecordingDisplay.NotRecording -> R.string.phone_not_recording_title
        }
    )
    if (phone is WatchPhoneRecordingDisplay.Active) {
        Button(
            onClick = onClick,
            icon = { Icon(painterResource(R.drawable.ic_hiking_24), contentDescription = null) },
            label = { Text(stringResource(R.string.phone_hike_label)) },
            secondaryLabel = { Text(status) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(WatchTestTags.PHONE_HIKE)
        )
    } else {
        OutlinedButton(
            onClick = onClick,
            icon = { Icon(painterResource(R.drawable.ic_hiking_24), contentDescription = null) },
            label = { Text(stringResource(R.string.phone_hike_label)) },
            secondaryLabel = { Text(status, maxLines = 2) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(WatchTestTags.PHONE_HIKE)
        )
    }
}

/** The hike this watch records, or one waiting for the hiker's choice; otherwise a way to start one. */
private val WatchRecordingState.needsTheHiker: Boolean
    get() = this is WatchRecordingState.Active ||
        this is WatchRecordingState.Interrupted ||
        this is WatchRecordingState.Unreadable ||
        this is WatchRecordingState.Unsaved

@Composable
private fun RecordHikeButton(
    watch: WatchRecordingState,
    waitingCount: Int,
    distanceUnit: DistanceUnit,
    onClick: () -> Unit
) {
    val resources = LocalResources.current
    val label = stringResource(
        when (watch) {
            is WatchRecordingState.Active -> watch.title
            is WatchRecordingState.Interrupted, is WatchRecordingState.Unreadable -> R.string.record_interrupted_title
            is WatchRecordingState.Unsaved -> R.string.record_unsaved_title
            else -> R.string.record_home_label
        }
    )
    val secondary = when {
        watch is WatchRecordingState.Active ->
            WatchFigureFormatter.distance(resources, watch.distanceMeters, distanceUnit)
        watch.needsTheHiker -> stringResource(R.string.record_on_this_watch)
        waitingCount > 0 -> pluralStringResource(R.plurals.record_waiting, waitingCount, waitingCount)
        else -> stringResource(R.string.record_on_this_watch)
    }
    val secondaryModifier = if (watch is WatchRecordingState.Active) {
        Modifier.readAs(WatchFigureFormatter.spokenDistance(resources, watch.distanceMeters, distanceUnit))
    } else {
        Modifier
    }
    // No icon: on a small watch at the largest font the label needs the whole row, or words such
    // as “Enregistrement” and “Registrazione” split across lines (WatchHomeRecordRowWordsTest).
    val modifier = Modifier
        .fillMaxWidth()
        .testTag(WatchTestTags.RECORD_HIKE)
    if (watch.needsTheHiker) {
        Button(
            onClick = onClick,
            label = { Text(label) },
            secondaryLabel = { Text(secondary, modifier = secondaryModifier, maxLines = 2) },
            modifier = modifier
        )
    } else {
        FilledTonalButton(
            onClick = onClick,
            label = { Text(label) },
            secondaryLabel = { Text(secondary, modifier = secondaryModifier, maxLines = 2) },
            modifier = modifier
        )
    }
}

@Composable
private fun FollowingButton(following: TrailFollowState, distanceUnit: DistanceUnit, onClick: () -> Unit) {
    val resources = LocalResources.current
    val metersLeft = following.reading.metersLeft
    val left = WatchFigureFormatter.distance(resources, metersLeft, distanceUnit)
    val spokenLeft = WatchFigureFormatter.spokenDistance(resources, metersLeft, distanceUnit)
    Button(
        onClick = onClick,
        label = { Text(following.title, style = LocalTextStyle.current.forTrailName()) },
        secondaryLabel = {
            Text(
                text = stringResource(R.string.follow_left, left),
                modifier = Modifier.readAs(stringResource(R.string.follow_left, spokenLeft))
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(WatchTestTags.FOLLOWING)
    )
}

/**
 * One kept trail: follow it, or take it off the watch. Removing asks first, because it cannot be
 * undone on the watch. A removal the watch could not save ([removeFailed]) says so, and Remove
 * stays to try again. A follow that Location being off kept from starting, or ended, says so while
 * it is off ([locationOff]), with the setting in place of Follow.
 */
@Composable
fun TrailDetailScreen(
    trail: WatchTrail,
    distanceUnit: DistanceUnit,
    isFollowing: Boolean,
    needsPermission: Boolean,
    serviceRefused: Boolean,
    onFollow: () -> Unit,
    onOpenFollow: () -> Unit,
    onOpenMap: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    removeFailed: Boolean = false,
    locationOff: Boolean = false,
    onOpenLocationSettings: () -> Unit = {}
) {
    var confirmingRemove by rememberSaveable { mutableStateOf(false) }
    val listState = rememberWatchListState()
    val offersSettings = locationOff && !needsPermission && !isFollowing
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = null,
            modifier = Modifier.fillMaxWidth()
        ) {
            item { TrailTitleHeader(trail.title) }
            item { DistanceText(trail.lengthMeters, distanceUnit) }
            if (needsPermission) {
                item { TrailNote(R.string.follow_permission_needed, WatchTestTags.PERMISSION_NOTE) }
            }
            if (serviceRefused && !needsPermission && !isFollowing) {
                item { TrailNote(R.string.follow_refusal_service, WatchTestTags.FOLLOW_REFUSAL) }
            }
            if (offersSettings) {
                item { LocationOffNote() }
                item { LocationSettingsButton(onOpenLocationSettings) }
            } else {
                item {
                    FollowButton(
                        isFollowing = isFollowing,
                        needsPermission = needsPermission,
                        serviceRefused = serviceRefused,
                        onClick = if (isFollowing) onOpenFollow else onFollow
                    )
                }
            }
            item { MapButton(onOpenMap) }
            if (!isFollowing) {
                if (removeFailed) {
                    item { TrailNote(R.string.remove_failed, WatchTestTags.REMOVE_FAILED) }
                }
                item {
                    OutlinedButton(
                        onClick = { confirmingRemove = true },
                        label = { Text(stringResource(R.string.remove_action)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(WatchTestTags.REMOVE_BUTTON)
                    )
                }
            }
            item { MapCredits() }
        }
    }
    RemoveTrailDialog(
        visible = confirmingRemove,
        onDismiss = { confirmingRemove = false },
        onConfirm = {
            confirmingRemove = false
            onRemove()
        }
    )
}

/** A short note on a trail's screen, read by TalkBack when it appears. */
@Composable
private fun TrailNote(@StringRes text: Int, tag: String) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .watchListTextPadding()
            .testTag(tag)
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun RemoveTrailDialog(visible: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(WatchTestTags.REMOVE_CONFIRM)
            )
        },
        title = { Text(stringResource(R.string.remove_confirm_title)) },
        text = { Text(stringResource(R.string.remove_confirm_body)) }
    )
}

@Composable
private fun FollowButton(isFollowing: Boolean, needsPermission: Boolean, serviceRefused: Boolean, onClick: () -> Unit) {
    val label = when {
        isFollowing -> R.string.following_label
        needsPermission -> R.string.follow_permission_allow
        serviceRefused -> R.string.record_try_again
        else -> R.string.follow_action
    }
    Button(
        onClick = onClick,
        label = { Text(stringResource(label)) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(WatchTestTags.FOLLOW_BUTTON)
    )
}

@Composable
private fun MapButton(onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        label = { Text(stringResource(R.string.map_action)) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(WatchTestTags.OPEN_MAP)
    )
}

/**
 * Whose map [MapButton] opens, in the full wording their terms ask for where there is no link to
 * follow. The map itself has room for their names alone (`MapCredit`).
 */
@Composable
private fun MapCredits() {
    Text(
        text = WatchTrailMap.CREDIT.printedLines.joinToString(separator = "\n"),
        style = MaterialTheme.typography.bodyExtraSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .watchListTextPadding()
            .testTag(WatchTestTags.MAP_CREDITS)
    )
}

/**
 * Following a trail on the wrist: whether the hiker is on it, how much is left, and the next turn.
 * A junction warning shows on top for a few seconds as the wrist is tapped, and is read once by
 * TalkBack.
 *
 * With [position] too old to go by ([isPositionStale]) it says that it is finding the hiker, in place
 * of whether they are on the trail, and tells of no turn, warned of or next: so many meters from
 * where they were would send them wrong at another fork. What is left and walked stays, as it stood.
 *
 * Every row has a key, so a list scrolled down to the buttons keeps them in place as the turn above them
 * goes and comes back.
 */
@Composable
fun TrailFollowScreen(
    state: TrailFollowState,
    position: State<WatchFollowPosition?>,
    elapsedRealtimeMillis: () -> Long,
    distanceUnit: DistanceUnit,
    onOpenMap: () -> Unit,
    onStop: () -> Unit,
    onDismissCue: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberWatchListState()
    val isPositionStale = isPositionStale(position, elapsedRealtimeMillis).value
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = null,
            modifier = Modifier.fillMaxWidth()
        ) {
            item(key = "title") { TrailTitleHeader(state.title) }
            item(key = "status") {
                // One row for both: the list holds the first row in view in its place, so with the title
                // scrolled away a warning in a row of its own would come up above the screen.
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    state.cue?.takeUnless { isPositionStale }?.let { shown ->
                        key(shown.id) { JunctionCueCard(shown, distanceUnit, onDismissCue) }
                    }
                    Text(
                        text = stringResource(state.reading.status(isPositionStale).label),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .watchListTextPadding()
                            .testTag(WatchTestTags.FOLLOW_STATUS)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
            followFigures(state.reading, isPositionStale, distanceUnit)
            item(key = "map") { MapButton(onOpenMap) }
            item(key = "stop") {
                FilledTonalButton(
                    onClick = onStop,
                    label = { Text(stringResource(R.string.follow_stop)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WatchTestTags.STOP_FOLLOWING)
                )
            }
            item(key = "credits") { MapCredits() }
        }
    }
}

private fun ScalingLazyListScope.followFigures(
    reading: WatchFollowReading,
    isPositionStale: Boolean,
    distanceUnit: DistanceUnit
) {
    if (!reading.hasReachedEnd) {
        item(key = "left") {
            val resources = LocalResources.current
            val left = WatchFigureFormatter.distance(resources, reading.metersLeft, distanceUnit)
            val spokenLeft = WatchFigureFormatter.spokenDistance(resources, reading.metersLeft, distanceUnit)
            Text(
                text = stringResource(R.string.follow_left, left),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .watchListTextPadding()
                    .testTag(WatchTestTags.FOLLOW_LEFT)
                    .readAs(stringResource(R.string.follow_left, spokenLeft))
            )
        }
        item(key = "walked") {
            val walked = WatchFigureFormatter.percent(reading.coveredFraction, LocalResources.current.figureLocale)
            Text(
                text = stringResource(R.string.follow_walked, walked),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.watchListTextPadding()
            )
        }
    }
    reading.nextJunction?.takeUnless { isPositionStale }?.let { ahead ->
        item(key = "next-turn") {
            val resources = LocalResources.current
            Text(
                text = WatchFigureFormatter.junctionAhead(resources, ahead, distanceUnit),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .watchListTextPadding()
                    .testTag(WatchTestTags.NEXT_JUNCTION)
                    .readAs(WatchFigureFormatter.spokenJunctionAhead(resources, ahead, distanceUnit))
            )
        }
    }
}

internal val WatchFollowStatus.label: Int
    @StringRes get() = when (this) {
        WatchFollowStatus.FINDING_LOCATION -> R.string.follow_finding
        WatchFollowStatus.ON_TRAIL -> R.string.follow_on_trail
        WatchFollowStatus.OFF_TRAIL -> R.string.follow_off_trail
        WatchFollowStatus.REACHED_END -> R.string.follow_reached_end
    }

/** A junction warning, over the figures or the map, until it is tapped or [TrailFollowController] ends it. */
@Composable
internal fun JunctionCueCard(
    shown: ShownJunctionCue,
    distanceUnit: DistanceUnit,
    onDismissCue: (Int) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = CardDefaults.ContentPadding,
    textStyle: TextStyle = MaterialTheme.typography.titleSmall
) {
    val resources = LocalResources.current
    Card(
        onClick = { onDismissCue(shown.id) },
        contentPadding = contentPadding,
        modifier = modifier
            .fillMaxWidth()
            .testTag(WatchTestTags.JUNCTION_CUE)
            .semantics { liveRegion = LiveRegionMode.Assertive }
    ) {
        Text(
            text = WatchFigureFormatter.junctionCue(resources, shown.cue, distanceUnit),
            style = textStyle,
            modifier = Modifier.readAs(WatchFigureFormatter.spokenJunctionCue(resources, shown.cue, distanceUnit))
        )
    }
}

/**
 * A kept trail's name as a screen's heading, whole however many lines it takes (the header's own
 * limit is three): the list scrolls, and two trails can share a long start. A word too long for a
 * line breaks where the line runs out, never hyphenated by the watch's language ([forTrailName]).
 */
@Composable
private fun TrailTitleHeader(title: String) {
    ListHeader(modifier = Modifier.semantics { heading() }) {
        Text(
            text = title,
            textAlign = TextAlign.Center,
            maxLines = Int.MAX_VALUE,
            style = LocalTextStyle.current.forTrailName()
        )
    }
}
