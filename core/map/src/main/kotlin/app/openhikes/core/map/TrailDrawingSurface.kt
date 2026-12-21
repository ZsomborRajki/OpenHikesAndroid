package app.openhikes.core.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailStroke
import org.maplibre.compose.map.MapUiOptions

// Leave the transform bindings intact. Consuming even the first down would exclude MapLibre
// from the entire gesture, including a second finger arriving after the line has begun.
internal val DrawingMapOptions = MapUiOptions {
    bindings {
        drag { enabled = false }
        tapDrag { enabled = false }
        longPress { enabled = false }
        tap { enabled = false }
        doubleTap { enabled = false }
    }
}

private const val REACH_DP = 30.0
private const val SAMPLE_DISTANCE_DP = 2

@Composable
internal fun TrailDrawingSurface(
    project: (Offset) -> GeoCoordinate?,
    metersPerDp: (Double) -> Double?,
    onStroke: (TrailStroke) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentProject by rememberUpdatedState(project)
    val scale by rememberUpdatedState(metersPerDp)
    val submit by rememberUpdatedState(onStroke)
    val path = remember { Path() }
    var samples by remember { mutableIntStateOf(0) }
    Canvas(
        modifier.fillMaxSize().pointerInput(Unit) {
            val spacing = SAMPLE_DISTANCE_DP.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val points = arrayListOf(down.position)
                path.moveTo(down.position.x, down.position.y)
                try {
                    do {
                        val change = awaitPointerEvent().changes.singleOrNull()
                            ?.takeIf { it.id == down.id && !it.isConsumed } ?: break
                        val point = change.position
                        if (!change.pressed || (point - points.last()).getDistance() >= spacing) {
                            points.add(point)
                            path.lineTo(point.x, point.y)
                            samples = points.size
                        }
                        if (!change.pressed) {
                            projectedStroke(points, currentProject, scale)?.let(submit)
                        }
                    } while (change.pressed)
                } finally {
                    path.reset()
                    samples = 0
                }
            }
        }
    ) {
        if (samples > 1) {
            drawPath(path, Color.White, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(
                path,
                TrailDraftAccentColor,
                style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

private fun projectedStroke(
    points: List<Offset>,
    project: (Offset) -> GeoCoordinate?,
    metersPerDp: (Double) -> Double?
): TrailStroke? {
    val line = points.mapNotNull(project)
    if (line.size != points.size) return null
    return metersPerDp(line[line.size / 2].latitude)?.let { scale ->
        TrailStroke(line, REACH_DP * scale).takeIf { it.isLine }
    }
}
