package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.ColorInt
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailWidgetProjection
import app.openhikes.core.model.WalkSharePoint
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
    private const val CASING_LIGHT_ALPHA = 217
    private const val CASING_DARK_ALPHA = 140
    private const val GRID_ALPHA_LIGHT = 18
    private const val GRID_ALPHA_DARK = 26
    private const val CASING_WIDTH_BONUS = 2.5f
    private const val DOT_DASH_LENGTH = 0.5f
    private const val DOT_DASH_GAP_FACTOR = 2.0f
    private const val FIX_RING_MULTIPLIER = 2.6f
    private const val FIX_DOT_MULTIPLIER = 1.6f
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
     * cased walked trail runs, and an optional live position marker.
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
        isDarkTheme: Boolean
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
            isDarkTheme = isDarkTheme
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
        isDarkTheme: Boolean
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
            casingArgb = if (isDarkTheme) {
                Color.argb(CASING_DARK_ALPHA, 0, 0, 0)
            } else {
                Color.argb(CASING_LIGHT_ALPHA, BYTE_MASK, BYTE_MASK, BYTE_MASK)
            }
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
        @ColorInt casingArgb: Int?
    ) {
        val projected = TrailWidgetProjection.project(
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            widthPx = widthPx.toDouble(),
            heightPx = heightPx.toDouble(),
            insetPx = insetPx.toDouble()
        ) ?: return

        val strokeWidth = max(lineWidthPx, 1.5f)
        drawPausedStretches(canvas, projected.pausedStretches, tintColorArgb, strokeWidth)
        drawWalkedRuns(canvas, projected.walkedRuns, tintColorArgb, strokeWidth, casingArgb)
        projected.liveFixPoint?.let { point ->
            drawLiveFixDot(canvas, point, tintColorArgb, strokeWidth)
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

    private fun drawLiveFixDot(
        canvas: Canvas,
        point: WalkSharePoint,
        @ColorInt tintColorArgb: Int,
        strokeWidth: Float
    ) {
        val ringRadius = strokeWidth * FIX_RING_MULTIPLIER / 2f
        val dotRadius = strokeWidth * FIX_DOT_MULTIPLIER / 2f
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColorArgb
            style = Paint.Style.FILL
        }
        canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), ringRadius, ringPaint)
        canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), dotRadius, dotPaint)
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
}
