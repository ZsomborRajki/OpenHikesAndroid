package app.openhikes.wear.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchMapPoint
import app.openhikes.core.model.WatchMapWindow
import app.openhikes.core.model.WatchTrailMap
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The map: the [pictures] there are, the trail over them, its start and finish, and the hiker.
 *
 * Walked stretches are one solid line on a dark casing, so it stands out from forest, water, and
 * paths alike. Ground crossed in a pause is faint dots with no casing, under everything else, so it
 * never reads as trail. Off the trail, a dashed line leads from the hiker to the nearest point of
 * it. The colors are the map's own and never the watch's dynamic ones, as on the phone.
 *
 * With [isAmbient] the ground is black and everything on it thin outlines, which keeps most of an
 * always-on screen dark.
 */
@Composable
internal fun TrailMapCanvas(
    map: WatchTrailMap,
    camera: TrailMapCamera,
    pictures: Map<TileAddress, ImageBitmap>,
    hiker: TrailMapHiker,
    isAmbient: Boolean,
    modifier: Modifier = Modifier
) {
    val lines = remember(map) { TrailMapLines(map) }
    Canvas(modifier.pointerInput(map, camera, hiker) { moveMap(map, camera, hiker) }) {
        val position = hiker.position()
        val standing = position?.let { map.place(it.coordinate) }
        val window = camera.window(standing)
        val toScreen = MapToScreen(window, center, size.minDimension / 2)
        if (!isAmbient) {
            for (placement in camera.placements(window, size.maxDimension.toDouble() / size.minDimension)) {
                val picture = pictures[placement.square] ?: continue
                val corner = toScreen(WatchMapPoint(placement.left, placement.top))
                val opposite = toScreen(WatchMapPoint(placement.left + placement.side, placement.top + placement.side))
                // Whole pixels from shared edges, so neighbors meet with neither a gap nor an overlap.
                val left = corner.x.roundToInt()
                val top = corner.y.roundToInt()
                drawImage(
                    image = picture,
                    dstOffset = IntOffset(left, top),
                    dstSize = IntSize(opposite.x.roundToInt() - left, opposite.y.roundToInt() - top)
                )
            }
        }
        drawTrail(lines, toScreen, isAmbient)
        map.points.lastOrNull()?.let { drawFinish(toScreen(it), isAmbient) }
        map.points.firstOrNull()?.let { drawStart(toScreen(it), isAmbient) }
        if (position != null && standing != null) {
            val at = toScreen(standing)
            if (position.offTrailMeters > RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS) {
                drawWayBack(at, toScreen(map.place(position.nearestOnTrail)), isAmbient)
            }
            drawHiker(at, hiker.heading(), hiker.isStale(), isAmbient)
        }
    }
}

/** Where the map's places fall on the screen. */
private class MapToScreen(private val window: WatchMapWindow, private val middle: Offset, halfScreen: Float) {
    val pixelsPerWorld: Double = halfScreen / window.radius

    operator fun invoke(point: WatchMapPoint) = Offset(
        x = middle.x + ((point.x - window.center.x) * pixelsPerWorld).toFloat(),
        y = middle.y + ((point.y - window.center.y) * pixelsPerWorld).toFloat()
    )
}

/**
 * The trail's line, built once and drawn at any zoom. Measured from the trail's middle, in units
 * close to a pixel close up: a world unit is far too coarse for a path's floats.
 */
private class TrailMapLines(map: WatchTrailMap) {
    val origin: WatchMapPoint = map.overviewWindow.center
    val unitsPerWorld: Double = UNITS_ACROSS / map.closeUpRadius
    val walked: List<Path> = map.walkedRuns.map { path(map, it) }
    val paused: List<Path> = map.pausedStretches.map { path(map, it) }

    private fun path(map: WatchTrailMap, range: IntRange) = Path().apply {
        for (index in range) {
            val point = map.points[index]
            val x = ((point.x - origin.x) * unitsPerWorld).toFloat()
            val y = ((point.y - origin.y) * unitsPerWorld).toFloat()
            if (index == range.first) moveTo(x, y) else lineTo(x, y)
        }
    }

    private companion object {
        const val UNITS_ACROSS = 256.0
    }
}

private fun DrawScope.drawTrail(lines: TrailMapLines, toScreen: MapToScreen, isAmbient: Boolean) {
    val start = toScreen(lines.origin)
    val scale = (toScreen.pixelsPerWorld / lines.unitsPerWorld).toFloat()
    val width = (if (isAmbient) AMBIENT_LINE else LINE).toPx() / scale
    val color = if (isAmbient) AmbientLine else TrailLine
    withTransform({
        translate(start.x, start.y)
        scale(scale, scale, Offset.Zero)
    }) {
        val dots = PathEffect.dashPathEffect(floatArrayOf(DOT.toPx() / scale, DOT_GAP.toPx() / scale))
        lines.paused.forEach { drawPath(it, color, alpha = PAUSED_ALPHA, style = line(width, dots)) }
        if (!isAmbient) {
            // Every casing before any line: where the trail crosses itself, neither cuts the other.
            val casing = line(CASING.toPx() / scale)
            lines.walked.forEach { drawPath(it, Casing, alpha = CASING_ALPHA, style = casing) }
        }
        val solid = line(width)
        lines.walked.forEach { drawPath(it, color, style = solid) }
    }
}

private fun line(width: Float, effect: PathEffect? = null) =
    Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect)

private fun DrawScope.drawStart(at: Offset, isAmbient: Boolean) {
    if (isAmbient) {
        drawCircle(Color.Black, radius = START.toPx(), center = at)
        drawCircle(AmbientLine, radius = START.toPx(), center = at, style = Stroke(AMBIENT_LINE.toPx()))
    } else {
        drawCircle(Casing, radius = (START + 1.dp).toPx(), center = at)
        drawCircle(Color.White, radius = START.toPx(), center = at)
        drawCircle(TrailLine, radius = START.toPx() / 2, center = at)
    }
}

/** A flag whose pole stands on the trail's last point. */
private fun DrawScope.drawFinish(at: Offset, isAmbient: Boolean) {
    val top = at.y - FLAG_HEIGHT.toPx()
    val flag = Path().apply {
        moveTo(at.x, at.y)
        lineTo(at.x, top)
        lineTo(at.x + FLAG_WIDTH.toPx(), top + FLAG_DEPTH.toPx() / 2)
        lineTo(at.x, top + FLAG_DEPTH.toPx())
    }
    if (isAmbient) {
        drawPath(flag, AmbientLine, style = line(AMBIENT_LINE.toPx()))
    } else {
        drawPath(flag, Casing, style = line(CASING.toPx()))
        drawPath(flag, Color.White, style = line(FLAG_LINE.toPx()))
        drawPath(flag, Color.White)
    }
}

private fun DrawScope.drawWayBack(from: Offset, to: Offset, isAmbient: Boolean) {
    val dashes = PathEffect.dashPathEffect(floatArrayOf(DASH.toPx(), DASH_GAP.toPx()))
    if (!isAmbient) {
        drawLine(Casing, from, to, CASING.toPx(), StrokeCap.Round, alpha = CASING_ALPHA)
    }
    val width = (if (isAmbient) AMBIENT_LINE else WAY_BACK).toPx()
    drawLine(if (isAmbient) AmbientLine else Color.White, from, to, width, pathEffect = dashes)
}

private fun DrawScope.drawHiker(at: Offset, heading: Double?, isStale: Boolean, isAmbient: Boolean) {
    if (isAmbient) {
        drawAmbientHiker(at, isStale)
        return
    }
    val color = if (isStale) StaleHiker else Hiker
    if (heading != null && !isStale) {
        rotate(heading.toFloat(), at) {
            val arrow = Path().apply {
                moveTo(at.x, at.y - ARROW_TIP.toPx())
                lineTo(at.x + ARROW_HALF_WIDTH.toPx(), at.y - HIKER.toPx())
                lineTo(at.x - ARROW_HALF_WIDTH.toPx(), at.y - HIKER.toPx())
                close()
            }
            drawPath(arrow, Color.White, style = line(CASING.toPx() / 2))
            drawPath(arrow, color)
        }
    }
    drawCircle(Color.White, radius = (HIKER + HIKER_RIM).toPx(), center = at)
    drawCircle(color, radius = HIKER.toPx(), center = at)
}

/**
 * A small bold ring where the hiker is. Where they last were, a wide ring of thin dashes, for somewhere
 * around there: size, weight, and gaps tell the two apart without color, and it lights fewer pixels.
 */
private fun DrawScope.drawAmbientHiker(at: Offset, isStale: Boolean) {
    val radius = (if (isStale) LAST_SEEN else HIKER).toPx()
    val dash = (PI * radius / LAST_SEEN_DASHES).toFloat()
    val ring = if (isStale) {
        Stroke(AMBIENT_LINE.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
    } else {
        Stroke(LINE.toPx())
    }
    drawCircle(Color.Black, radius = radius, center = at)
    drawCircle(Color.White, radius = radius, center = at, style = ring)
}

/**
 * A finger moves the map close up. The whole trail does not move, and a drag from the left edge is
 * never taken: both are left to the watch's swipe back, as is any drag before it is one.
 */
private suspend fun PointerInputScope.moveMap(map: WatchTrailMap, camera: TrailMapCamera, hiker: TrailMapHiker) {
    val edge = SWIPE_BACK_EDGE.toPx()
    fun move(by: Offset) {
        val standing = hiker.position()?.let { map.place(it.coordinate) }
        val worldPerPixel = camera.window(standing).radius / (max(1, minOf(size.width, size.height)) / 2.0)
        camera.drag(standing, by.x * worldPerPixel, by.y * worldPerPixel)
    }
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (camera.look == TrailMapLook.WHOLE_TRAIL || down.position.x < edge) return@awaitEachGesture
        val started = awaitTouchSlopOrCancellation(down.id) { change, over ->
            change.consume()
            move(over)
        } ?: return@awaitEachGesture
        drag(started.id) { change ->
            move(change.positionChange())
            change.consume()
        }
    }
}

/** Where the watch's swipe back starts, as `SwipeToDismissBox`'s own edge. */
private val SWIPE_BACK_EDGE = 30.dp

private val TrailLine = Color(PineWatchPalette.PRIMARY)
private val Casing = Color(0xFF0B1210)

/** The phone's hiker dot (`HikerDotColor` in `:core:map`). */
private val Hiker = Color(0xFF1A73E8)
private val StaleHiker = Color(0xFF80868B)
private val AmbientLine = Color(0xFFB8BDB9)

private const val PAUSED_ALPHA = 0.6f
private const val CASING_ALPHA = 0.8f
private const val LAST_SEEN_DASHES = 8

private val LINE: Dp = 3.5.dp
private val CASING: Dp = 6.5.dp
private val AMBIENT_LINE: Dp = 1.5.dp
private val WAY_BACK: Dp = 2.dp
private val DASH: Dp = 5.dp
private val DASH_GAP: Dp = 5.dp
private val DOT: Dp = 0.5.dp
private val DOT_GAP: Dp = 6.dp
private val START: Dp = 5.dp
private val FLAG_HEIGHT: Dp = 15.dp
private val FLAG_WIDTH: Dp = 10.dp
private val FLAG_DEPTH: Dp = 8.dp
private val FLAG_LINE: Dp = 2.dp
private val HIKER: Dp = 6.dp
private val HIKER_RIM: Dp = 2.dp
private val LAST_SEEN: Dp = 11.dp
private val ARROW_TIP: Dp = 17.dp
private val ARROW_HALF_WIDTH: Dp = 6.dp
