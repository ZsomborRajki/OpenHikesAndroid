package app.openhikes.core.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.HikingRoutesStyle
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Draws a [HikingRouteSignRow]: each route's number in a white box framed in its network's color,
 * as Waymarked Trails draws one, side by side. Sizes are Waymarked Trails' in tile pixels, one tile
 * pixel a dp (see [HikingRoutesRenderPlan]), drawn at [density] pixels a dp so the sign is sharp.
 */
internal class HikingRouteSignRenderer(private val density: Float) {
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(CONDENSED_FAMILY, Typeface.BOLD)
        textSize = FONT_SIZE_DP * density
        color = android.graphics.Color.BLACK
        textAlign = Paint.Align.LEFT
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = android.graphics.Color.WHITE
    }

    /** One sign's width in dp: square, or as wide as its number needs. */
    fun widthDp(sign: WaymarkSign): Float {
        val text = textPaint.measureText(sign.reference) / density
        return maxOf(SIDE_DP, ceil(text + 2 * (TEXT_PADDING_DP + FRAME_WIDTH_DP)))
    }

    fun render(row: HikingRouteSignRow): Bitmap {
        val widths = row.signs.map(::widthDp)
        val totalDp = widths.sum() + GAP_DP * (widths.size - 1).coerceAtLeast(0)
        val bitmap = createBitmap(
            width = (totalDp * density).roundToInt().coerceAtLeast(1),
            height = (SIDE_DP * density).roundToInt().coerceAtLeast(1)
        )
        val canvas = Canvas(bitmap)
        // MapLibre may resolve several sign images at once through this renderer, so the frame's
        // color lives in a paint of this render's own, never in one another render could recolor.
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = FRAME_WIDTH_DP * density
        }
        var left = 0f
        row.signs.forEachIndexed { index, sign ->
            drawSign(canvas, framePaint, sign, left * density, widths[index] * density)
            left += widths[index] + GAP_DP
        }
        return bitmap
    }

    private fun drawSign(canvas: Canvas, framePaint: Paint, sign: WaymarkSign, left: Float, width: Float) {
        val height = SIDE_DP * density
        val frame = RectF(left, 0f, left + width, height)
        canvas.drawRect(frame, fillPaint)
        val inset = framePaint.strokeWidth / 2
        framePaint.color = HikingRoutesStyle.signFrame(sign.network).toInt()
        canvas.drawRect(frame.left + inset, inset, frame.right - inset, height - inset, framePaint)
        val textWidth = textPaint.measureText(sign.reference)
        val capHeight = -textPaint.fontMetrics.ascent * CAP_HEIGHT_OF_ASCENT
        canvas.drawText(sign.reference, frame.centerX() - textWidth / 2, frame.centerY() + capHeight / 2, textPaint)
    }

    companion object {
        /** A sign's height in dp, and its width with no text. */
        const val SIDE_DP = 16f
        const val FRAME_WIDTH_DP = 1.2f
        const val GAP_DP = 2f
        private const val TEXT_PADDING_DP = 2.5f
        private const val FONT_SIZE_DP = 7.5f
        private const val CAP_HEIGHT_OF_ASCENT = 0.7f
        private const val CONDENSED_FAMILY = "sans-serif-condensed"
    }
}
