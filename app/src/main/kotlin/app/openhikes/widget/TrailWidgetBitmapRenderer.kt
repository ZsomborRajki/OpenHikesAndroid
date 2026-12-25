package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.DirectedTrailWidgetRuns
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailWidgetPosition
import app.openhikes.core.model.TrailWidgetProjection
import app.openhikes.core.model.WalkSharePoint
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Off-main Android [Canvas] renderer producing crisp anti-aliased route bitmaps and bottom progress
 * hairlines for [TrailGlanceWidget], [TrailStatsGlanceWidget] and their Compose widget previews.
 */
object TrailWidgetBitmapRenderer {
    const val RECORDING_TINT_ARGB: Int = 0xFFDC2626.toInt()
    const val DEFAULT_TRAIL_TINT_ARGB: Int = 0xFF2E7D32.toInt()

    private const val PAUSED_ALPHA = 102
    private const val GRID_ALPHA_LIGHT = 18
    private const val GRID_ALPHA_DARK = 26
    private const val CASING_WIDTH_BONUS = 2.5f
    private const val DOT_DASH_LENGTH = 0.5f
    private const val DOT_DASH_GAP_FACTOR = 2.0f
    private const val FIX_RING_MULTIPLIER = 2.6f
    private const val FIX_DOT_MULTIPLIER = 1.6f
    private const val AHEAD_WIDTH_SHARE = 0.52f
    private const val GRID_DIVISIONS = 4
    private const val HEX_LENGTH_RGB = 6
    private const val HEX_LENGTH_RGBA = 8
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8
    private const val SHIFT_ALPHA = 24
    private const val BYTE_MASK = 0xFF
    private const val HEX_RADIX = 16
    private const val MIN_BITMAP_PX = 16
    private const val PROGRESS_MIN_WIDTH_PX = 40
    private const val PROGRESS_MIN_HEIGHT_PX = 4

    /**
     * Parses a `#RRGGBB` or `#RRGGBBAA` route tint hex into an Android ARGB color integer.
     */
    @ColorInt
    fun parseTintHex(tintHex: String?, @ColorInt fallback: Int = DEFAULT_TRAIL_TINT_ARGB): Int {
        val cleaned = tintHex?.trim()?.removePrefix("#").orEmpty()
        val parsed = cleaned.toLongOrNull(HEX_RADIX) ?: return fallback
        return when (cleaned.length) {
            HEX_LENGTH_RGB -> {
                val r = ((parsed ushr SHIFT_RED) and BYTE_MASK.toLong()).toInt()
                val g = ((parsed ushr SHIFT_GREEN) and BYTE_MASK.toLong()).toInt()
                val b = (parsed and BYTE_MASK.toLong()).toInt()
                Color.argb(BYTE_MASK, r, g, b)
            }
            HEX_LENGTH_RGBA -> {
                val r = ((parsed ushr SHIFT_ALPHA) and BYTE_MASK.toLong()).toInt()
                val g = ((parsed ushr SHIFT_RED) and BYTE_MASK.toLong()).toInt()
                val b = ((parsed ushr SHIFT_GREEN) and BYTE_MASK.toLong()).toInt()
                val a = (parsed and BYTE_MASK.toLong()).toInt()
                Color.argb(a, r, g, b)
            }
            else -> fallback
        }
    }

    /**
     * Renders a transparent [Bitmap] with subtle cartographic grid lines, dotted paused stretches,
     * cased walked trail runs, and an optional live position marker. The line keeps [insetPx] from
     * the sides, [insetTopPx] from the top and [insetBottomPx] from the bottom.
     */
    @Suppress("LongParameterList")
    fun renderTrailBitmap(
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int>,
        liveFix: GeoCoordinate?,
        @ColorInt tintColorArgb: Int,
        lineWidthPx: Float,
        widthPx: Int,
        heightPx: Int,
        insetPx: Float,
        isDarkTheme: Boolean,
        insetTopPx: Float = insetPx,
        insetBottomPx: Float = insetPx,
        markEnds: Boolean = false,
        position: TrailWidgetPosition? = null
    ): Bitmap {
        val safeWidth = widthPx.coerceAtLeast(MIN_BITMAP_PX)
        val safeHeight = heightPx.coerceAtLeast(MIN_BITMAP_PX)
        val bitmap = createBitmap(safeWidth, safeHeight)
        drawTrail(
            canvas = Canvas(bitmap),
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            tintColorArgb = tintColorArgb,
            lineWidthPx = lineWidthPx,
            widthPx = safeWidth,
            heightPx = safeHeight,
            insetPx = insetPx,
            insetTopPx = insetTopPx,
            insetBottomPx = insetBottomPx,
            isDarkTheme = isDarkTheme,
            markEnds = markEnds,
            position = position
        )
        return bitmap
    }

    /**
     * Draws [renderTrailBitmap]'s grid, line and live position onto [canvas], fitted to a
     * [widthPx] by [heightPx] area at its origin, so another renderer can put them on its own ground.
     */
    @Suppress("LongParameterList")
    internal fun drawTrail(
        canvas: Canvas,
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int>,
        liveFix: GeoCoordinate?,
        @ColorInt tintColorArgb: Int,
        lineWidthPx: Float,
        widthPx: Int,
        heightPx: Int,
        insetPx: Float,
        isDarkTheme: Boolean,
        insetTopPx: Float = insetPx,
        insetBottomPx: Float = insetPx,
        markEnds: Boolean = false,
        position: TrailWidgetPosition? = null
    ) {
        drawSubtleGrid(canvas, widthPx, heightPx, isDarkTheme)
        drawLine(
            canvas = canvas,
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            tintColorArgb = tintColorArgb,
            lineWidthPx = lineWidthPx,
            widthPx = widthPx,
            heightPx = heightPx,
            insetPx = insetPx,
            insetTopPx = insetTopPx,
            insetBottomPx = insetBottomPx,
            casingArgb = when {
                markEnds -> trailCasing(tintColorArgb)
                isDarkTheme -> DARK_CASING_ARGB
                else -> LIGHT_CASING_ARGB
            },
            markEnds = markEnds,
            position = position
        )
    }

    /**
     * Draws the trail alone, fitted as [drawTrail] fits it: its paused stretches, its walked runs
     * cased in [casingArgb] where there is one, and the live position. Nothing in it depends on the
     * theme without a casing, so it can lie over a ground the launcher colors.
     */
    @Suppress("LongParameterList")
    internal fun drawLine(
        canvas: Canvas,
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int>,
        liveFix: GeoCoordinate?,
        @ColorInt tintColorArgb: Int,
        lineWidthPx: Float,
        widthPx: Int,
        heightPx: Int,
        insetPx: Float,
        @ColorInt casingArgb: Int?,
        insetTopPx: Float = insetPx,
        insetBottomPx: Float = insetPx,
        markEnds: Boolean = false,
        position: TrailWidgetPosition? = null
    ) {
        val projected = TrailWidgetProjection.project(
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            widthPx = widthPx.toDouble(),
            heightPx = heightPx.toDouble(),
            insetPx = insetPx.toDouble(),
            insetTopPx = insetTopPx.toDouble(),
            insetBottomPx = insetBottomPx.toDouble(),
            position = position
        ) ?: return

        val strokeWidth = max(lineWidthPx, 1.5f)
        val markGround = if (markEnds) trailMarkGround(tintColorArgb) else Color.WHITE
        drawPausedStretches(canvas, projected.pausedStretches, tintColorArgb, strokeWidth)
        val directed = projected.directedRuns
        if (directed == null) {
            drawWalkedRuns(canvas, projected.walkedRuns, tintColorArgb, strokeWidth, casingArgb)
        } else {
            drawDirectedRuns(canvas, directed, tintColorArgb, strokeWidth, casingArgb)
        }
        if (markEnds && projected.walkedRuns.isNotEmpty()) {
            // The hiker's dot covers the end it stands on, all but the corners of the end's mark.
            val dotRadius = strokeWidth * FIX_RING_MULTIPLIER / 2f
            val hikerAtEnd = projected.liveFixPoint?.let { it.distanceTo(projected.end) < dotRadius } ?: false
            drawEndMarks(
                canvas = canvas,
                start = projected.start,
                end = projected.end.takeUnless { hikerAtEnd },
                width = strokeWidth,
                tint = tintColorArgb,
                ground = markGround
            )
        }
        projected.liveFixPoint?.let { point ->
            drawLiveFixDot(canvas, point, tintColorArgb, strokeWidth, markGround)
        }
    }

    /**
     * Renders a crisp rounded-cap progress hairline bitmap for the bottom edge of a followed trail.
     */
    fun renderProgressBarBitmap(
        fraction: Double,
        @ColorInt tintColorArgb: Int,
        @ColorInt trackColorArgb: Int,
        widthPx: Int,
        heightPx: Int
    ): Bitmap {
        val safeWidth = widthPx.coerceAtLeast(PROGRESS_MIN_WIDTH_PX)
        val safeHeight = heightPx.coerceAtLeast(PROGRESS_MIN_HEIGHT_PX)
        val bitmap = createBitmap(safeWidth, safeHeight)
        val canvas = Canvas(bitmap)
        val radius = safeHeight / 2f

        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = trackColorArgb
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(0f, 0f, safeWidth.toFloat(), safeHeight.toFloat()), radius, radius, trackPaint)

        val clamped = if (fraction.isFinite()) fraction.coerceIn(0.0, 1.0) else 0.0
        val fillWidth = (safeWidth * clamped).roundToInt().toFloat()
        if (fillWidth > 0f) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColorArgb
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(
                RectF(0f, 0f, max(fillWidth, safeHeight.toFloat()), safeHeight.toFloat()),
                radius,
                radius,
                fillPaint
            )
        }
        return bitmap
    }

    /** A transparent mask. The launcher supplies the foreground color on every theme change. */
    internal fun gridMask(): Bitmap {
        val edge = TrailWidgetPixels.GRID_EDGE
        return createBitmap(edge, edge).also { drawSubtleGrid(Canvas(it), edge, edge, isDarkTheme = true) }
    }

    private fun drawSubtleGrid(canvas: Canvas, width: Int, height: Int, isDarkTheme: Boolean) {
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDarkTheme) {
                Color.argb(GRID_ALPHA_DARK, BYTE_MASK, BYTE_MASK, BYTE_MASK)
            } else {
                Color.argb(GRID_ALPHA_LIGHT, 0, 0, 0)
            }
            strokeWidth = 1f
            style = Paint.Style.STROKE
        }
        for (i in 1 until GRID_DIVISIONS) {
            val x = width * i / GRID_DIVISIONS.toFloat()
            val y = height * i / GRID_DIVISIONS.toFloat()
            canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
        }
    }

    private fun drawPausedStretches(
        canvas: Canvas,
        stretches: List<List<WalkSharePoint>>,
        @ColorInt tintColorArgb: Int,
        strokeWidth: Float
    ) {
        if (stretches.isEmpty()) return
        val path = buildMultiPolylinePath(stretches)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(
                PAUSED_ALPHA,
                Color.red(tintColorArgb),
                Color.green(tintColorArgb),
                Color.blue(tintColorArgb)
            )
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            pathEffect = DashPathEffect(floatArrayOf(DOT_DASH_LENGTH, strokeWidth * DOT_DASH_GAP_FACTOR), 0f)
        }
        canvas.drawPath(path, paint)
    }

    private fun drawWalkedRuns(
        canvas: Canvas,
        runs: List<List<WalkSharePoint>>,
        @ColorInt tintColorArgb: Int,
        strokeWidth: Float,
        @ColorInt casingArgb: Int?
    ) {
        if (runs.isEmpty()) return
        val path = buildMultiPolylinePath(runs)
        if (casingArgb != null) {
            val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = casingArgb
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth + CASING_WIDTH_BONUS
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawPath(path, casingPaint)
        }

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColorArgb
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, linePaint)
    }

    private fun drawDirectedRuns(
        canvas: Canvas,
        runs: DirectedTrailWidgetRuns,
        @ColorInt tint: Int,
        width: Float,
        @ColorInt casing: Int?
    ) {
        val behind = buildMultiPolylinePath(runs.behind)
        val ahead = buildMultiPolylinePath(runs.ahead)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        // A translucent tint is composited once where the two widths cross or overlap.
        fun drawPair(@ColorInt color: Int, extraWidth: Float) {
            val alpha = Color.alpha(color)
            val layer = if (alpha < BYTE_MASK) canvas.saveLayerAlpha(null, alpha) else canvas.save()
            paint.color = color or Color.BLACK
            paint.strokeWidth = width * AHEAD_WIDTH_SHARE + extraWidth
            canvas.drawPath(ahead, paint)
            paint.strokeWidth = width + extraWidth
            canvas.drawPath(behind, paint)
            canvas.restoreToCount(layer)
        }
        casing?.let { drawPair(it, CASING_WIDTH_BONUS) }
        drawPair(tint, 0f)
    }

    private fun drawLiveFixDot(
        canvas: Canvas,
        point: WalkSharePoint,
        @ColorInt tintColorArgb: Int,
        strokeWidth: Float,
        @ColorInt ground: Int
    ) {
        val ringRadius = strokeWidth * FIX_RING_MULTIPLIER / 2f
        val dotRadius = strokeWidth * FIX_DOT_MULTIPLIER / 2f
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ground
            style = Paint.Style.FILL
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColorArgb
            style = Paint.Style.FILL
        }
        canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), ringRadius, ringPaint)
        canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), dotRadius, dotPaint)
    }
}

private fun buildMultiPolylinePath(lines: List<List<WalkSharePoint>>): Path {
    val path = Path()
    for (line in lines) {
        if (line.size < 2) continue
        path.moveTo(line.first().x.toFloat(), line.first().y.toFloat())
        for (index in 1 until line.size) {
            path.lineTo(line[index].x.toFloat(), line[index].y.toFloat())
        }
    }
    return path
}

// Each a share of the line's width, from the mark's middle to its edge. The hiker's dot is 1.3, so
// neither mark outweighs it.
private const val START_GROUND = 1.25f
private const val START_RING = 0.95f
private const val START_HOLE = 0.45f
private const val END_GROUND = 1.45f
private const val END_FILL = 0.95f

/** How near its start a line has to end to be a loop, marked once. */
private const val LOOP_GAP = 3f

private const val LIGHT_CASING_ARGB: Int = 0xD9FFFFFF.toInt()
private const val DARK_CASING_ARGB: Int = 0x8C000000.toInt()
private const val MARK_MIN_CONTRAST = 3.0

/** Keeps the thin way ahead visible when the launcher changes the ground behind the bitmap. */
@ColorInt
internal fun trailCasing(@ColorInt tint: Int): Int =
    if (trailMarkGround(tint) == Color.WHITE) LIGHT_CASING_ARGB else DARK_CASING_ARGB

/** Pale route colors supply the light side of the contrast when the casing and marks are dark. */
@ColorInt
internal fun trailMarkGround(@ColorInt tint: Int): Int =
    if (ColorUtils.calculateContrast(tint or Color.BLACK, Color.WHITE) >= MARK_MIN_CONTRAST) {
        Color.WHITE
    } else {
        Color.BLACK
    }

/**
 * The stored route's start as a ring and its [end] as a square on its corner, on the same
 * contrasting ground as the hiker's dot. A hiker walking it back to front arrives at the ring.
 */
private fun drawEndMarks(
    canvas: Canvas,
    start: WalkSharePoint,
    end: WalkSharePoint?,
    width: Float,
    @ColorInt tint: Int,
    @ColorInt ground: Int
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val opaqueTint = tint or Color.BLACK
    if (end != null && end.distanceTo(start) >= width * LOOP_GAP) {
        paint.color = ground
        canvas.drawPath(diamond(end, width * END_GROUND), paint)
        paint.color = opaqueTint
        canvas.drawPath(diamond(end, width * END_FILL), paint)
    }
    for ((share, color) in listOf(START_GROUND to ground, START_RING to opaqueTint, START_HOLE to ground)) {
        paint.color = color
        canvas.drawCircle(start.x.toFloat(), start.y.toFloat(), width * share, paint)
    }
}

private fun diamond(center: WalkSharePoint, reach: Float): Path = Path().apply {
    val x = center.x.toFloat()
    val y = center.y.toFloat()
    moveTo(x, y - reach)
    lineTo(x + reach, y)
    lineTo(x, y + reach)
    lineTo(x - reach, y)
    close()
}

private fun WalkSharePoint.distanceTo(other: WalkSharePoint): Double = hypot(x - other.x, y - other.y)
