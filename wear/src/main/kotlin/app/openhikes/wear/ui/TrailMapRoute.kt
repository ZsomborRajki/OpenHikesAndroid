package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.LocalAmbientModeManager
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.wear.follow.TrailFollowState

/**
 * Collects what [TrailMapScreen] shows of the trail [hikeId]. The hiker is on it only while they
 * follow this trail, and the compass runs only then, with the screen lit. While they do, the line is the
 * one the follow measures them against, not that of a newer copy on the shelf. A trail taken off the
 * watch closes the screen.
 */
@Composable
internal fun TrailMapRoute(
    hikeId: String,
    shelf: WatchTrailShelf?,
    following: TrailFollowState?,
    distanceUnit: DistanceUnit,
    onDismissCue: (Int) -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TrailMapViewModel = hiltViewModel()
) {
    val followedTrail by viewModel.followedTrail.collectAsStateWithLifecycle()
    val trail = followedTrail?.takeIf { it.hikeId == hikeId } ?: shelf?.trail(hikeId)
    if (trail == null) {
        if (shelf != null) LaunchedEffect(Unit) { onGone() }
        return
    }
    val map by produceState<WatchTrailMap?>(initialValue = null, trail) { value = viewModel.mapOf(trail) }
    val held = viewModel.held.collectAsStateWithLifecycle()
    val pictures = remember(held) {
        TrailMapPictures(held = { held.value.orEmpty() }, load = viewModel::picture)
    }
    val followed = following?.takeIf { it.hikeId == hikeId }
    val isAmbient = LocalAmbientModeManager.current?.currentAmbientMode is AmbientMode.Ambient
    val nobody = remember { mutableStateOf<WatchFollowPosition?>(null) }
    val position = if (followed == null) nobody else viewModel.position.collectAsStateWithLifecycle()
    val noHeading = remember { mutableStateOf<Double?>(null) }
    val heading = if (followed == null || isAmbient) {
        noHeading
    } else {
        viewModel.heading.collectAsStateWithLifecycle(initialValue = null)
    }
    map?.let {
        TrailMapScreen(
            title = trail.title,
            map = it,
            pictures = pictures,
            following = followed,
            distanceUnit = distanceUnit,
            position = position,
            heading = heading,
            onDismissCue = onDismissCue,
            elapsedRealtimeMillis = viewModel::elapsedRealtimeMillis,
            modifier = modifier
        )
    }
}
