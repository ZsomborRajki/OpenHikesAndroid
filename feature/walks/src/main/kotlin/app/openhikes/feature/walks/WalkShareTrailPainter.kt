package app.openhikes.feature.walks

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkShareMapPoster
import app.openhikes.core.model.WalkSharePoint
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The color a share card's line is drawn in, and the thin edge that keeps it apart from the picture:
 * dark round a light line, light round the dark one.
 */
internal object WalkShareLineColors {
    /** How strong the edge round a light line is, and round the dark one. */
    const val DARK_CASING_OPACITY = 0.45f
    private const val LIGHT_CASING_OPACITY = 0.6f

    /** Not quite black, which on a photograph reads as a hole in it. */
    private const val BLACK_LINE_GREY = 20

    fun lineArgb(color: WalkShareLineColor, tintArgb: Int): Int = when (color) {
        WalkShareLineColor.WHITE -> Color.WHITE
        WalkShareLineColor.TRAIL -> tintArgb
        WalkShareLineColor.BLACK -> Color.rgb(BLACK_LINE_GREY, BLACK_LINE_GREY, BLACK_LINE_GREY)
    }

    fun casingArgb(color: WalkShareLineColor): Int = when (color) {
        WalkShareLineColor.WHITE, WalkShareLineColor.TRAIL -> withAlpha(Color.BLACK, DARK_CASING_OPACITY)
        WalkShareLineColor.BLACK -> withAlpha(Color.WHITE, LIGHT_CASING_OPACITY)
    }
}

/** The colors a trail is drawn in: its line, and the casing that keeps it apart from the picture. */
internal data class WalkShareTrailColors(val lineArgb: Int, val casingArgb: Int)

/**
 * How a trail is stroked, in units of the card (`width / 402`): the route box's line, or the map
 * poster's.
 *
 * The line has a thin casing rather than a shadow. A shadow is a blur, and under a line a few units
 * wide it reads as a smudge on the photograph; a casing is the edge a map gives every route.
 */
internal data class WalkShareTrailStroke(
    val lineWidth: Float,
    val casingWidth: Float,
    val faintWidthShare: Float,
    val faintOpacity: Float,
    val markRadiusShare: Float,
    val markRingShare: Float
) {
    companion object {
        val Route = WalkShareTrailStroke(
            lineWidth = WalkShareCardMetrics.ROUTE_LINE_WIDTH,
            casingWidth = WalkShareCardMetrics.ROUTE_CASING_WIDTH,
            faintWidthShare = WalkShareCardMetrics.ROUTE_OUTLINE_WIDTH_SHARE,
            faintOpacity = WalkShareCardMetrics.ROUTE_OUTLINE_OPACITY,
            markRadiusShare = WalkShareCardMetrics.ROUTE_MARK_SHARE,
            markRingShare = WalkShareCardMetrics.ROUTE_MARK_RING_SHARE
        )

        val Poster = WalkShareTrailStroke(
            lineWidth = WalkShareMapPoster.LINE_WIDTH.toFloat(),
            casingWidth = WalkShareMapPoster.CASING_WIDTH.toFloat(),
            faintWidthShare = WalkShareMapPoster.FAINT_WIDTH_SHARE.toFloat(),
            faintOpacity = WalkShareMapPoster.FAINT_OPACITY.toFloat(),
            markRadiusShare = WalkShareMapPoster.DOT_RADIUS_SHARE.toFloat(),
            markRingShare = WalkShareMapPoster.DOT_RING_SHARE.toFloat()
        )
    }
}

/**
 * Strokes a share card's trail onto an Android [Canvas]: faint where the walk did not cover it, the
 * covered stretches firm over it, a dot where it starts and a ring where it ends. With nothing
 * covered to draw (a trail edited since the walk) the whole trail is firm.
 *
 * Each walked run is its own subpath of one path, so a paused transfer between two runs is never
 * drawn, and the faint outline is one stroke that does not darken where its runs overlap.
 */
internal object WalkShareTrailPainter {
    private const val HALF = 2f

    /**
     * @param trail one line per walked run, in the canvas's pixels.
     * @param walked the covered stretches, in the canvas's pixels.
     * @param metric the card's unit times the box's scale.
     */
    fun draw(
        canvas: Canvas,
        trail: List<List<WalkSharePoint>>,
        walked: List<List<WalkSharePoint>>,
        colors: WalkShareTrailColors,
        stroke: WalkShareTrailStroke,
        metric: Float
    ) {
        val line = stroke.lineWidth * metric
        val edge = stroke.casingWidth * metric
        if (walked.isEmpty()) {
            strokeCased(canvas, path(trail), colors, opacity = 1f, width = line, edge = edge)
        } else {
            val faint = line * stroke.faintWidthShare
            strokeCased(canvas, path(trail), colors, stroke.faintOpacity, faint, edge)
            strokeCased(canvas, path(walked), colors, opacity = 1f, width = line, edge = edge)
        }
        val lineArgb = colors.lineArgb
        val casingArgb = colors.casingArgb
        val start = trail.firstOrNull { it.isNotEmpty() }?.first() ?: return
        val finish = trail.lastOrNull { it.isNotEmpty() }?.last() ?: return
        val radius = line * stroke.markRadiusShare
        val ring = edge * stroke.markRingShare
        val solidCasing = withAlpha(casingArgb, 1f)
        // A loop ends on its start, and one mark says both.
        if (hypot(finish.x - start.x, finish.y - start.y) > (radius * HALF).toDouble()) {
            mark(canvas, finish, radius, fill = solidCasing, ringArgb = lineArgb, ringWidth = ring)
        }
        mark(canvas, start, radius, fill = lineArgb, ringArgb = solidCasing, ringWidth = ring)
    }

    private fun strokeCased(
        canvas: Canvas,
        path: Path,
        colors: WalkShareTrailColors,
        opacity: Float,
        width: Float,
        edge: Float
    ) {
        canvas.drawPath(path, strokePaint(scaledAlpha(colors.casingArgb, opacity), width + edge * HALF))
        canvas.drawPath(path, strokePaint(scaledAlpha(colors.lineArgb, opacity), width))
    }

    private fun mark(
        canvas: Canvas,
        center: WalkSharePoint,
        radius: Float,
        fill: Int,
        ringArgb: Int,
        ringWidth: Float
    ) {
        val cx = center.x.toFloat()
        val cy = center.y.toFloat()
        canvas.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ringWidth
            color = ringArgb
        }
        canvas.drawCircle(cx, cy, radius, ring)
    }

    private fun path(lines: List<List<WalkSharePoint>>): Path = Path().apply {
        for (line in lines) {
            if (line.size < 2) continue
            moveTo(line.first().x.toFloat(), line.first().y.toFloat())
            for (index in 1 until line.size) {
                lineTo(line[index].x.toFloat(), line[index].y.toFloat())
            }
        }
    }

    private fun strokePaint(argb: Int, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = argb
    }

    private fun scaledAlpha(argb: Int, opacity: Float): Int = withAlpha(argb, Color.alpha(argb) / MAX_ALPHA * opacity)
}

private const val MAX_ALPHA = 255f

/** [colorArgb] with its alpha set to [fraction] of opaque. */
internal fun withAlpha(colorArgb: Int, fraction: Float): Int {
    val alpha = (fraction.coerceIn(0f, 1f) * MAX_ALPHA).roundToInt()
    return Color.argb(alpha, Color.red(colorArgb), Color.green(colorArgb), Color.blue(colorArgb))
}
