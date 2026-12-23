package app.openhikes.wear.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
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
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientTickEffect
import androidx.wear.compose.foundation.CurvedDirection
import androidx.wear.compose.foundation.CurvedLayout
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.curvedText
import app.openhikes.core.model.CompassPoint
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchMapPoint
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.wear.R
import app.openhikes.wear.follow.TrailFollowState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * A kept trail on its map, with the hiker on it while they follow it ([following]).
 *
 * It opens on the whole trail; the one button goes close up on the hiker, where a finger moves the
 * map, and back. Pictures the phone has not sent yet leave the line on black: the trail can be
 * followed all the same. With the wrist down the ground goes black, and the hiker moves only as often
 * as the time of day does.
 */
@Composable
internal fun TrailMapScreen(
    title: String,
    map: WatchTrailMap,
    pictures: TrailMapPictures,
    following: TrailFollowState?,
    distanceUnit: DistanceUnit,
    position: State<WatchFollowPosition?>,
    heading: State<Double?>,
    onDismissCue: (Int) -> Unit,
    nowEpochMillis: () -> Long,
    modifier: Modifier = Modifier,
    camera: TrailMapCamera = rememberSaveable(map, saver = TrailMapCamera.saver(map)) { TrailMapCamera(map) }
) {
    val isAmbient = LocalAmbientModeManager.current?.currentAmbientMode is AmbientMode.Ambient
    val shownPosition = atAmbientCadence(position, isAmbient)
    val isStale = isStale(position, nowEpochMillis)
    val hiker = remember(shownPosition, heading, isStale) {
        TrailMapHiker(shownPosition::value, heading::value, isStale::value)
    }
    val drawn = loadedPictures(map, camera, pictures, shownPosition)
    val facing by remember(heading) { derivedStateOf { heading.value?.let(CompassPoint::facing) } }
    val resources = LocalResources.current
    ScreenScaffold(modifier = modifier) {
        TrailMapCanvas(
            map = map,
            camera = camera,
            pictures = drawn,
            hiker = hiker,
            isAmbient = isAmbient,
            modifier = Modifier
                .fillMaxSize()
                .testTag(WatchTestTags.TRAIL_MAP)
                .semantics {
                    // An old fix says nothing of where the hiker is now, as the gray dot shows.
                    val current = shownPosition.value?.takeUnless { isStale.value }
                    val direction = facing?.takeUnless { isStale.value }
                    contentDescription =
                        TrailMapSpeech.describe(resources, title, following, distanceUnit, current, direction)
                }
        )
        if (!isAmbient) {
            MapCredit(isShown = { drawn.isNotEmpty() })
            MapActionButton(camera, position)
            if (following != null) MapNotice(following, distanceUnit, onDismissCue)
        }
    }
}

/** What the hiker has to know over the map: a turn coming up, or else that they are off the trail. */
@Composable
private fun BoxScope.MapNotice(following: TrailFollowState, distanceUnit: DistanceUnit, onDismissCue: (Int) -> Unit) {
    val reading = following.reading
    val status = when {
        reading.hasReachedEnd -> R.string.follow_reached_end
        reading.isOnTrail == null -> R.string.follow_finding
        reading.isOnTrail == false -> R.string.follow_off_trail
        else -> null
    }
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 28.dp)
            .fillMaxWidth(NOTICE_WIDTH)
    ) {
        val cue = following.cue
        if (cue != null) {
            JunctionCueCard(cue, distanceUnit, onDismissCue)
        } else if (status != null) {
            Text(
                text = stringResource(status),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.large)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag(WatchTestTags.MAP_STATUS)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun BoxScope.MapActionButton(camera: TrailMapCamera, position: State<WatchFollowPosition?>) {
    val action by remember(camera, position) { derivedStateOf { camera.action(hasHiker = position.value != null) } }
    FilledTonalIconButton(
        onClick = { camera.perform(action) },
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 20.dp)
            .size(48.dp)
            .testTag(WatchTestTags.MAP_ACTION)
    ) {
        Icon(painterResource(action.icon), contentDescription = stringResource(action.label))
    }
}

/**
 * Whose map it is, along the edge under the button, whenever any of it is drawn. The full credits are on
 * the screen the map was opened from (`MapCredits`), a swipe back.
 */
@Composable
private fun BoxScope.MapCredit(isShown: () -> Boolean) {
    if (!isShown()) return
    val ground = MaterialTheme.colorScheme.background.copy(alpha = CREDIT_GROUND_ALPHA)
    val color = MaterialTheme.colorScheme.onSurface
    CurvedLayout(
        anchor = BOTTOM_DEGREES,
        angularDirection = CurvedDirection.Angular.CounterClockwise,
        modifier = Modifier
            .align(Alignment.Center)
            .fillMaxSize()
            .testTag(WatchTestTags.MAP_CREDIT)
    ) {
        curvedText(
            text = WatchTrailMap.CREDIT.compactText,
            maxSweepAngle = CREDIT_SWEEP_DEGREES,
            background = ground,
            color = color,
            fontSize = 9.sp
        )
    }
}

/**
 * The pictures under the screen, read as the map moves onto them and let go of once it has moved
 * off: those of a whole trail at once would be tens of megabytes.
 */
@Composable
private fun loadedPictures(
    map: WatchTrailMap,
    camera: TrailMapCamera,
    pictures: TrailMapPictures,
    position: State<WatchFollowPosition?>
): Map<TileAddress, ImageBitmap> {
    val loaded = remember(map) { mutableStateMapOf<TileAddress, ImageBitmap>() }
    val source by rememberUpdatedState(pictures)
    LaunchedEffect(map, camera, position) {
        snapshotFlow {
            val hiker: WatchMapPoint? = position.value?.let { map.place(it.coordinate) }
            val held = source.held()
            camera.placements(camera.window(hiker), LOAD_REACH).map { it.square }.filter { it in held }.toSet()
        }.collectLatest { wanted ->
            for (square in wanted - loaded.keys) source.load(square)?.let { loaded[square] = it }
            loaded.keys.retainAll(wanted)
        }
    }
    return loaded
}

/** [state] as it is with the wrist up, and with it down only as it was at the last ambient tick. */
@Composable
private fun <T> atAmbientCadence(state: State<T>, isAmbient: Boolean): State<T> {
    val ambientModeManager = LocalAmbientModeManager.current
    return if (isAmbient && ambientModeManager != null) {
        val held = remember(state) { mutableStateOf(state.value) }
        ambientModeManager.AmbientTickEffect { held.value = state.value }
        held
    } else {
        state
    }
}

/** Whether the last fix is over [STALE_MILLIS] old, as when the signal is lost under trees. */
@Composable
private fun isStale(position: State<WatchFollowPosition?>, nowEpochMillis: () -> Long): State<Boolean> {
    val stale = remember { mutableStateOf(false) }
    val now by rememberUpdatedState(nowEpochMillis)
    LaunchedEffect(position) {
        snapshotFlow { position.value?.fixEpochMillis }.collectLatest { taken ->
            val left = if (taken == null) 0L else taken + STALE_MILLIS - now()
            stale.value = taken != null && left <= 0L
            if (left > 0L) {
                delay(left)
                stale.value = true
            }
        }
    }
    return stale
}

private val TrailMapAction.icon: Int
    @DrawableRes get() = when (this) {
        TrailMapAction.FOLLOW_LOCATION -> R.drawable.ic_my_location_24
        TrailMapAction.ZOOM_IN -> R.drawable.ic_zoom_in_24
        TrailMapAction.SHOW_WHOLE_TRAIL -> R.drawable.ic_zoom_out_map_24
    }

private val TrailMapAction.label: Int
    @StringRes get() = when (this) {
        TrailMapAction.FOLLOW_LOCATION -> R.string.map_follow_location
        TrailMapAction.ZOOM_IN -> R.string.map_zoom_in
        TrailMapAction.SHOW_WHOLE_TRAIL -> R.string.map_show_whole_trail
    }

/** The phone's map takes a fix up to this old for where the hiker is (`LocationFreshness`). */
private const val STALE_MILLIS = 30_000L

/** Pictures are read a little past the screen's edge, so a walk onto the next one shows no gap. */
private const val LOAD_REACH = 1.15
private const val NOTICE_WIDTH = 0.72f
private const val BOTTOM_DEGREES = 90f
private const val CREDIT_SWEEP_DEGREES = 160f
private const val CREDIT_GROUND_ALPHA = 0.6f
