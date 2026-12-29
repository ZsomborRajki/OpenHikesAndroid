package app.openhikes.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.map.mapMarkerObstruction
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapScaleBar
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.MapScaleReading
import app.openhikes.core.model.MapScaleUnit
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/** Widest the bar may be drawn; the round distance it shows is chosen to fit. */
private const val SCALE_BAR_MAX_WIDTH_DP = 96.0

/** How long the bar stays after the last zoom change, as in Google Maps. */
internal const val MAP_SCALE_BAR_LINGER_MILLIS = 1_500L

/** Zoom is compared in hundredths of a level, so float noise while panning does not count. */
private const val ZOOM_STEPS_PER_LEVEL = 100
private val ScaleBarCorner = 8.dp
private val ScaleBarHorizontalPadding = 8.dp
private val ScaleBarVerticalPadding = 4.dp
private val ScaleBarLineHeight = 6.dp
private val ScaleBarStroke = 1.5.dp

@Stable
internal class MapScaleBarState(reading: State<MapScaleReading>) {
    val reading by reading
    var isZooming by mutableStateOf(false)
        private set

    private val opacity = Animatable(0f)
    val alpha by opacity.asState()
    val isVisible by derivedStateOf { alpha > 0f }
    var canSizeBar by mutableStateOf(false)

    suspend fun observeVisibility() {
        // The expanded sheet removes the slot, but the fade must still start when the zoom expires.
        snapshotFlow { isZooming && canSizeBar }.collectLatest { show ->
            opacity.animateTo(if (show) 1f else 0f, spring(stiffness = Spring.StiffnessMediumLow))
        }
    }

    suspend fun observeZoom() {
        snapshotFlow { (reading.zoom * ZOOM_STEPS_PER_LEVEL).roundToInt() }
            .distinctUntilChanged()
            // The zoom the map starts at is not a zoom gesture.
            .drop(1)
            .collectLatest {
                isZooming = true
                delay(MAP_SCALE_BAR_LINGER_MILLIS)
                isZooming = false
            }
    }
}

/**
 * Keep the zoom timer and fade above the layout choice. The compass can move the bar into a different
 * slot on the same frame as a zoom, or while the bar lingers or fades.
 * Only the observer and the visible bar read the per-frame scale.
 */
@Composable
internal fun rememberMapScaleBarState(readingFlow: StateFlow<MapScaleReading>): MapScaleBarState {
    val reading = readingFlow.collectAsStateWithLifecycle()
    val state = remember(reading) { MapScaleBarState(reading) }
    LaunchedEffect(state) { state.observeZoom() }
    LaunchedEffect(state) { state.observeVisibility() }
    return state
}

/** Choose a round distance for the space this placement gives the bar, even on a narrow map. */
@Composable
internal fun MapScaleBarSlot(state: MapScaleBarState, distanceUnit: DistanceUnit, modifier: Modifier = Modifier) {
    // Keeps the last bar on screen while it fades, even if the scale has become unknown.
    var lastBar by remember { mutableStateOf<MapScaleBar?>(null) }
    BoxWithConstraints(modifier = modifier) {
        val lineRoomDp = if (constraints.hasBoundedWidth) {
            (maxWidth - ScaleBarHorizontalPadding * 2).value.toDouble()
        } else {
            SCALE_BAR_MAX_WIDTH_DP
        }
        // Also read while the bar fades, so its line stays true until it is gone.
        val bar = if (state.isZooming || state.isVisible) {
            MapScaleBarPolicy.resolve(
                metersPerDp = state.reading.metersPerDp,
                maxWidthDp = minOf(SCALE_BAR_MAX_WIDTH_DP, lineRoomDp),
                unit = distanceUnit
            )
        } else {
            null
        }
        SideEffect {
            if (bar != null) lastBar = bar
            state.canSizeBar = bar != null
        }
        if (state.isVisible) {
            val shownBar = bar ?: lastBar ?: return@BoxWithConstraints
            MapScaleBarIndicator(bar = shownBar, modifier = Modifier.graphicsLayer { alpha = state.alpha })
        }
    }
}

/**
 * The bar itself: a round distance over a line of exactly that length on the map, on an opaque
 * tonal surface so it stays legible over any map style.
 */
@Composable
internal fun MapScaleBarIndicator(bar: MapScaleBar, modifier: Modifier = Modifier) {
    val label = scaleLabel(bar)
    val description = stringResource(R.string.map_scale_description, label)
    val lineColor = MaterialTheme.colorScheme.onSurfaceVariant
    // A Material Surface intercepts touches even without an onClick. Let map gestures
    // start right through the scale, including when it occupies the last strip of map.
    Box(
        modifier = modifier
            .shadow(2.dp, RoundedCornerShape(ScaleBarCorner))
            .background(MaterialTheme.colorScheme.mapControlSurface)
            .mapMarkerObstruction()
            .testTag(OpenHikesTestTags.MAP_SCALE_BAR)
            .semantics(mergeDescendants = true) { contentDescription = description }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = ScaleBarHorizontalPadding, vertical = ScaleBarVerticalPadding)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                // The surface already announces the scale as one phrase.
                modifier = Modifier.clearAndSetSemantics {}
            )
            Canvas(
                modifier = Modifier
                    .width(bar.widthDp.dp)
                    .height(ScaleBarLineHeight)
            ) {
                val stroke = ScaleBarStroke.toPx()
                val inset = stroke / 2f
                val baseline = size.height - inset
                drawLine(
                    lineColor,
                    Offset(inset, baseline),
                    Offset(size.width - inset, baseline),
                    stroke,
                    StrokeCap.Round
                )
                drawLine(lineColor, Offset(inset, 0f), Offset(inset, baseline), stroke, StrokeCap.Round)
                drawLine(
                    lineColor,
                    Offset(size.width - inset, 0f),
                    Offset(size.width - inset, baseline),
                    stroke,
                    StrokeCap.Round
                )
            }
        }
    }
}

@Composable
private fun scaleLabel(bar: MapScaleBar): String {
    val unitRes = when (bar.unit) {
        MapScaleUnit.METERS -> R.string.map_scale_meters
        MapScaleUnit.KILOMETERS -> R.string.map_scale_kilometers
        MapScaleUnit.FEET -> R.string.map_scale_feet
        MapScaleUnit.MILES -> R.string.map_scale_miles
    }
    return stringResource(unitRes, HikeMetricsFormatter.formatCount(bar.value))
}
