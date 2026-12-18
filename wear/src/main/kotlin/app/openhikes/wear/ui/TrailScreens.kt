package app.openhikes.wear.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.LocalTextStyle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchTrail
import app.openhikes.wear.R
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import kotlinx.coroutines.delay

/**
 * The watch app's first screen: the phone's hike, the trail being followed, and the trails sent
 * from the phone.
 *
 * A hike the phone is recording outranks a trail followed on the watch, so it comes first while
 * it runs; otherwise the follow does.
 */
@Composable
fun WatchHomeScreen(
    phone: WatchPhoneRecordingDisplay,
    trails: List<WatchTrail>?,
    following: TrailFollowState?,
    onOpenPhone: () -> Unit,
    onOpenFollow: () -> Unit,
    onOpenTrail: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    // The home list has no title, so it opens with its first button in the middle of the screen,
    // clear of the time and the curve, rather than at its top.
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val phoneRecords = phone is WatchPhoneRecordingDisplay.Active
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = AutoCenteringParams(itemIndex = 0),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (phoneRecords) item { PhoneHikeButton(phone, onOpenPhone) }
            if (following != null) item { FollowingButton(following, onOpenFollow) }
            if (!phoneRecords) item { PhoneHikeButton(phone, onOpenPhone) }
            trailItems(trails = trails, followingHikeId = following?.hikeId, onOpenTrail = onOpenTrail)
        }
    }
}

private fun ScalingLazyListScope.trailItems(
    trails: List<WatchTrail>?,
    followingHikeId: String?,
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
            val resources = LocalResources.current
            FilledTonalButton(
                onClick = { onOpenTrail(trail.hikeId) },
                label = { Text(trail.title) },
                secondaryLabel = {
                    Text(
                        if (trail.hikeId == followingHikeId) {
                            stringResource(R.string.following_label)
                        } else {
                            WatchFigureFormatter.distance(resources, trail.lengthMeters, trail.distanceUnit)
                        }
                    )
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
            label = { Text(stringResource(R.string.tile_label)) },
            secondaryLabel = { Text(status) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(WatchTestTags.PHONE_HIKE)
        )
    } else {
        OutlinedButton(
            onClick = onClick,
            icon = { Icon(painterResource(R.drawable.ic_hiking_24), contentDescription = null) },
            label = { Text(stringResource(R.string.tile_label)) },
            secondaryLabel = { Text(status, maxLines = 2) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(WatchTestTags.PHONE_HIKE)
        )
    }
}

@Composable
private fun FollowingButton(following: TrailFollowState, onClick: () -> Unit) {
    val resources = LocalResources.current
    Button(
        onClick = onClick,
        label = { Text(following.title) },
        secondaryLabel = {
            Text(
                resources.getString(
                    R.string.follow_left,
                    WatchFigureFormatter.distance(resources, following.reading.metersLeft, following.distanceUnit)
                )
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(WatchTestTags.FOLLOWING)
    )
}

/**
 * One kept trail: follow it, or take it off the watch. Removing asks first, because it cannot be
 * undone on the watch.
 */
@Composable
fun TrailDetailScreen(
    trail: WatchTrail,
    isFollowing: Boolean,
    needsPermission: Boolean,
    onFollow: () -> Unit,
    onOpenFollow: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    var confirmingRemove by rememberSaveable { mutableStateOf(false) }
    val listState = rememberWatchListState()
    val resources = LocalResources.current
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = null,
            modifier = Modifier.fillMaxWidth()
        ) {
            item {
                // The whole name, however many lines it takes (the header's own limit is three):
                // the list scrolls, and two trails can share a long start. A word too long for a
                // line is hyphenated rather than broken at its last letter that fits.
                ListHeader(modifier = Modifier.semantics { heading() }) {
                    Text(
                        text = trail.title,
                        textAlign = TextAlign.Center,
                        maxLines = Int.MAX_VALUE,
                        style = LocalTextStyle.current.copy(hyphens = Hyphens.Auto)
                    )
                }
            }
            item { Text(WatchFigureFormatter.distance(resources, trail.lengthMeters, trail.distanceUnit)) }
            if (needsPermission) {
                item {
                    Text(
                        text = stringResource(R.string.follow_permission_needed),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .watchListTextPadding()
                            .testTag(WatchTestTags.PERMISSION_NOTE)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
            item { FollowButton(isFollowing, needsPermission, if (isFollowing) onOpenFollow else onFollow) }
            if (!isFollowing) {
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
private fun FollowButton(isFollowing: Boolean, needsPermission: Boolean, onClick: () -> Unit) {
    val label = when {
        isFollowing -> R.string.following_label
        needsPermission -> R.string.follow_permission_allow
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

/**
 * Following a trail on the wrist: whether the hiker is on it, how much is left, and the next turn.
 * A junction warning shows on top for a few seconds as the wrist is tapped, and is read once by
 * TalkBack.
 */
@Composable
fun TrailFollowScreen(
    state: TrailFollowState,
    onStop: () -> Unit,
    onDismissCue: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberWatchListState()
    ScreenScaffold(scrollState = listState, modifier = modifier) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            autoCentering = null,
            modifier = Modifier.fillMaxWidth()
        ) {
            item {
                ListHeader(modifier = Modifier.semantics { heading() }) {
                    Text(state.title, textAlign = TextAlign.Center, maxLines = 2)
                }
            }
            state.cue?.let { shown -> item(key = "cue-${shown.id}") { JunctionCueCard(shown, state, onDismissCue) } }
            followFigures(state)
            item {
                FilledTonalButton(
                    onClick = onStop,
                    label = { Text(stringResource(R.string.follow_stop)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WatchTestTags.STOP_FOLLOWING)
                )
            }
        }
    }
}

private fun ScalingLazyListScope.followFigures(state: TrailFollowState) {
    val reading = state.reading
    item {
        val status = when {
            reading.hasReachedEnd -> R.string.follow_reached_end
            reading.isOnTrail == null -> R.string.follow_finding
            reading.isOnTrail == true -> R.string.follow_on_trail
            else -> R.string.follow_off_trail
        }
        Text(
            text = stringResource(status),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .watchListTextPadding()
                .testTag(WatchTestTags.FOLLOW_STATUS)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
    if (!reading.hasReachedEnd) {
        item {
            val resources = LocalResources.current
            val left = WatchFigureFormatter.distance(resources, reading.metersLeft, state.distanceUnit)
            Text(
                text = stringResource(R.string.follow_left, left),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .watchListTextPadding()
                    .testTag(WatchTestTags.FOLLOW_LEFT)
            )
        }
        item {
            val walked = WatchFigureFormatter.percent(reading.coveredFraction, LocalResources.current.figureLocale)
            Text(
                text = stringResource(R.string.follow_walked, walked),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.watchListTextPadding()
            )
        }
    }
    reading.nextJunction?.let { ahead ->
        item {
            Text(
                text = WatchFigureFormatter.junctionAhead(LocalResources.current, ahead, state.distanceUnit),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .watchListTextPadding()
                    .testTag(WatchTestTags.NEXT_JUNCTION)
            )
        }
    }
}

@Composable
private fun JunctionCueCard(shown: ShownJunctionCue, state: TrailFollowState, onDismissCue: (Int) -> Unit) {
    val text = WatchFigureFormatter.junctionCue(LocalResources.current, shown.cue, state.distanceUnit)
    LaunchedEffect(shown.id) {
        delay(CUE_SHOWN_MILLIS)
        onDismissCue(shown.id)
    }
    Card(
        onClick = { onDismissCue(shown.id) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(WatchTestTags.JUNCTION_CUE)
            .semantics { liveRegion = LiveRegionMode.Assertive }
    ) {
        Text(text = text, style = MaterialTheme.typography.titleSmall)
    }
}

private const val CUE_SHOWN_MILLIS = 8_000L
