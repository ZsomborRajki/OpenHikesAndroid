package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.openhikes.core.model.HikerCameraTarget
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.MyLocationPolicy
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.layers.LocationIndicatorDefaults
import org.maplibre.compose.layers.LocationIndicatorLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.util.DpPadding
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.extensions.degrees
import org.maplibre.spatialk.units.extensions.meters

/**
 * Draws the hiker's live location dot, heading arrow, and accuracy ring on top of every route
 * layer.
 *
 * The dot keeps one fixed blue instead of following the theme: it is map content, like a route
 * tint, and has to read the same on the light, dark, terrain, and satellite styles.
 */
@Composable
@MaplibreComposable
internal fun HikerPositionLayers(hikerPositionState: StateFlow<HikerPosition?>) {
    val position by hikerPositionState.collectAsStateWithLifecycle()
    val current = position ?: return
    LocationIndicatorLayer(
        id = HIKER_POSITION_LAYER_ID,
        location = Position(longitude = current.coordinate.longitude, latitude = current.coordinate.latitude),
        bearing = current.headingDegrees?.let { Bearing.North + it.degrees },
        accuracyRadius = current.accuracyMeters?.meters,
        accuracyRadiusColor = HikerDotColor.copy(alpha = ACCURACY_FILL_ALPHA),
        accuracyRadiusBorderColor = HikerDotColor.copy(alpha = ACCURACY_BORDER_ALPHA),
        topImage = LocationIndicatorDefaults.topImage(color = HikerDotColor),
        bearingImage = LocationIndicatorDefaults.bearingImage(color = HikerDotColor),
        locationTransition = TransitionOptions(duration = DOT_TRANSITION_MILLIS.milliseconds)
    )
}

/**
 * Keeps the camera on the hiker while a tracking mode is active and reports when the hiker moves
 * the map by hand so the shell can release tracking.
 *
 * Tracking runs here, inside the renderer, instead of as shell camera commands: position and
 * compass updates are high-frequency and must not recompose the shell on every tick.
 *
 * The feeds are collected only while the screen is started. The map stays composed in the
 * background, so collecting for as long as it is composed would keep the GPS and compass
 * listeners registered after the hiker leaves the app.
 *
 * Each move keeps [focusPaddingState] clear, so the hiker stays in view above a raised sheet. A
 * change to it (the sheet settling at another height) re-centers the camera while following, and
 * does nothing while the camera is free.
 *
 * Moves are keyed on [MyLocationPolicy.cameraSubject], so a compass tick restarts the camera only
 * while heading-up, and a move counts as applied only once its animation finishes. A first move
 * cut short by the next fix therefore keeps its one-off zoom-in (or return to north-up) for the
 * next one instead of stopping partway. A heading-up move is the exception: it turns the map as
 * soon as it starts, so it counts at once and leaving heading-up always turns the map back.
 */
@Composable
internal fun HikerTrackingEffect(
    mapState: MapState,
    hikerPositionState: StateFlow<HikerPosition?>,
    hikerTrackingModeState: StateFlow<HikerTrackingMode>,
    focusPaddingState: State<DpPadding>,
    onUserCameraGesture: () -> Unit
) {
    val currentOnUserCameraGesture by rememberUpdatedState(onUserCameraGesture)
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(mapState) {
        snapshotFlow { mapState.isCameraMoving && mapState.cameraMoveReason == CameraMoveReason.Gesture }
            .distinctUntilChanged()
            .filter { isGestureMoving -> isGestureMoving }
            .collect { currentOnUserCameraGesture() }
    }

    LaunchedEffect(mapState, hikerPositionState, hikerTrackingModeState, focusPaddingState, lifecycle) {
        var lastAppliedMode = HikerTrackingMode.FREE
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(
                hikerTrackingModeState,
                hikerPositionState,
                snapshotFlow { focusPaddingState.value }
            ) { mode, position, focusPadding ->
                TrackingMove(mode, position?.let { MyLocationPolicy.cameraSubject(mode, it) }, focusPadding)
            }
                .distinctUntilChanged()
                .collectLatest { (mode, subject, focusPadding) ->
                    if (mode == HikerTrackingMode.FREE) lastAppliedMode = HikerTrackingMode.FREE
                    val target = subject?.let {
                        MyLocationPolicy.cameraTarget(
                            mode = mode,
                            lastAppliedMode = lastAppliedMode,
                            position = it,
                            currentZoom = mapState.cameraPosition.zoom
                        )
                    } ?: return@collectLatest
                    if (mode == HikerTrackingMode.FOLLOW_HEADING) lastAppliedMode = mode
                    mapState.animateCamera(
                        update = target.toCameraUpdate(focusPadding),
                        animation = CameraAnimation.Ease.Standard
                    )
                    lastAppliedMode = mode
                }
        }
    }
}

private data class TrackingMove(val mode: HikerTrackingMode, val subject: HikerPosition?, val focusPadding: DpPadding)

private fun HikerCameraTarget.toCameraUpdate(focusPadding: DpPadding): CameraUpdate = CameraUpdate(
    center = Position(longitude = center.longitude, latitude = center.latitude),
    zoom = zoom?.coerceIn(MapCameraState.MIN_ZOOM, MapCameraState.MAX_ZOOM),
    bearing = bearing,
    padding = focusPadding
)

internal val HikerDotColor = Color(0xFF1A73E8)
private const val HIKER_POSITION_LAYER_ID = "openhikes-hiker-position"
private const val ACCURACY_FILL_ALPHA = 0.15f
private const val ACCURACY_BORDER_ALPHA = 0.45f
private const val DOT_TRANSITION_MILLIS = 600
