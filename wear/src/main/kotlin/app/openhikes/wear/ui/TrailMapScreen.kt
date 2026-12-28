package app.openhikes.wear.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import app.openhikes.core.model.WatchFollowStatus
import app.openhikes.core.model.WatchMapPoint
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.wear.R
import app.openhikes.wear.follow.TrailFollowState
import kotlinx.coroutines.flow.collectLatest

/**
 * A kept trail on its map, with the hiker on it while they follow it ([following]).
 *
 * It opens on the whole trail; the one button goes close up on the hiker, where a finger moves the
 * map, and back. Pictures the phone has not sent yet leave the line on black: the trail can be
 * followed all the same. With the wrist down the ground goes black, and the hiker moves, or is marked
 * as lost, only as often as the time of day does.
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
    elapsedRealtimeMillis: () -> Long,
    modifier: Modifier = Modifier,
    camera: TrailMapCamera = rememberSaveable(map, saver = TrailMapCamera.saver(map)) { TrailMapCamera(map) }
) {
    val isAmbient = LocalAmbientModeManager.current?.currentAmbientMode is AmbientMode.Ambient
    val shownPosition = atAmbientCadence(position, isAmbient)
    val isStale = isPositionStale(shownPosition, elapsedRealtimeMillis)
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
            if (following != null) MapNotice(following, isStale.value, distanceUnit, onDismissCue)
        }
    }
}

/**
 * What the hiker has to know over the map: a turn coming up, or else that they are off the trail or
 * that their location is lost. On the trail the map says it.
 */
@Composable
private fun BoxScope.MapNotice(
    following: TrailFollowState,
    isPositionStale: Boolean,
    distanceUnit: DistanceUnit,
    onDismissCue: (Int) -> Unit
) {
    val cue = following.cue?.takeUnless { isPositionStale }
    val status = following.reading.status(isPositionStale).takeUnless { it == WatchFollowStatus.ON_TRAIL }
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 28.dp, bottom = ACTION_BOTTOM_INSET + ACTION_SIZE + 4.dp)
            .fillMaxWidth(if (cue != null) CUE_WIDTH else NOTICE_WIDTH)
    ) {
        if (cue != null) {
            // On a 192 dp watch, five lines at the largest font must fit between the clock and the button.
            JunctionCueCard(
                shown = cue,
                distanceUnit = distanceUnit,
                onDismissCue = onDismissCue,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    lineHeight = 13.sp,
                    letterSpacing = 0.sp,
                    textAlign = TextAlign.Center
                )
            )
        } else if (status != null) {
            Text(
                text = stringResource(status.label),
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
            .padding(bottom = ACTION_BOTTOM_INSET)
            .size(ACTION_SIZE)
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

/** Pictures are read a little past the screen's edge, so a walk onto the next one shows no gap. */
private const val LOAD_REACH = 1.15
private val ACTION_BOTTOM_INSET = 20.dp
private val ACTION_SIZE = 48.dp
private const val CUE_WIDTH = 0.78f
private const val NOTICE_WIDTH = 0.72f
private const val BOTTOM_DEGREES = 90f
private const val CREDIT_SWEEP_DEGREES = 160f
private const val CREDIT_GROUND_ALPHA = 0.6f
