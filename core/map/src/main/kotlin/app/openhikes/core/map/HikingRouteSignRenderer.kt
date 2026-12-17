package app.openhikes.core.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import app.openhikes.core.common.hikingroutes.OsmcSymbol
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.common.hikingroutes.WaymarkSignMeasure
import app.openhikes.core.model.HikingRoutesStyle
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Draws one hiking-routes sign with Android graphics (`WaymarkSign.swift` and `WaymarkShapes.swift`
 * on iOS): a route's painted waymark from its `osmc:symbol`, or its number in a white box, framed in
 * its network's color as Waymarked Trails frames one. Sizes are Waymarked Trails' in tile pixels,
 * one tile pixel a dp (see [HikingRoutesRenderPlan]), drawn at [density] pixels a dp.
 *
 * **A painted mark keeps its real colors** on every map. A pale [EDGE_DP] rim around the frame is
 * what keeps a dark sign, or a dark network's frame, from sinking into a dark map; on a light map
 * it is lost in the ground.
 */
internal class HikingRouteSignRenderer(private val density: Float) : WaymarkSignMeasure {
    /** A sign's width in dp, the same at every density: square, or as wide as its text needs. */
    fun widthDp(sign: WaymarkSign): Float {
        val text = sign.text ?: return SIDE_DP
        val measured = synchronized(measurePaint) { measurePaint.measureText(text) } / MEASURE_SCALE
        return ceil(measured + 2 * (TEXT_PADDING_DP + FRAME_WIDTH_DP)).coerceIn(SIDE_DP, MAXIMUM_WIDTH_DP)
    }

    override fun width(sign: WaymarkSign): Double = widthDp(sign).toDouble()

    /** The sign drawn, with its [EDGE_DP] rim on every side. */
    fun render(sign: WaymarkSign): Bitmap {
        val width = widthDp(sign)
        val bitmap = createBitmap(
            width = ((width + 2 * EDGE_DP) * density).roundToInt().coerceAtLeast(1),
            height = ((SIDE_DP + 2 * EDGE_DP) * density).roundToInt().coerceAtLeast(1)
        )
        val canvas = Canvas(bitmap)
        val edge = EDGE_DP * density
        val frame = RectF(edge, edge, edge + width * density, edge + SIDE_DP * density)
        // MapLibre may resolve several signs at once through this renderer, so every paint is made
        // for this render, never one another render could recolor.
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        fill.color = EDGE_COLOR
        canvas.drawRoundRect(
            RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()),
            edge,
            edge,
            fill
        )
        when (val content = sign.content) {
            is WaymarkSign.Content.Symbol -> {
                val symbol = content.symbol
                drawBackground(canvas, symbol.background, frame)
                val inside = RectF(frame).apply { inset(FRAME_WIDTH_DP * density, FRAME_WIDTH_DP * density) }
                for (foreground in symbol.foregrounds) {
                    WaymarkShapePainter.draw(canvas, foreground.shape, paintColor(foreground.paint), inside)
                }
                symbol.text?.let { drawText(canvas, it, paintColor(symbol.textPaint), frame) }
            }
            is WaymarkSign.Content.Reference -> {
                fill.color = paintColor(OsmcSymbol.Paint.WHITE)
                canvas.drawRect(frame, fill)
                drawText(canvas, content.text, paintColor(OsmcSymbol.Paint.BLACK), frame)
            }
        }
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = FRAME_WIDTH_DP * density
            color = HikingRoutesStyle.signFrame(sign.network).toInt()
        }
        val inset = framePaint.strokeWidth / 2
        canvas.drawRect(frame.left + inset, frame.top + inset, frame.right - inset, frame.bottom - inset, framePaint)
        return bitmap
    }

    private fun drawBackground(canvas: Canvas, background: OsmcSymbol.Background, frame: RectF) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val color = paintColor(background.paint)
        // A ring, a border or a disc stands on white, or on black where it is white itself.
        val isWhite = background.paint == OsmcSymbol.Paint.WHITE
        val field = paintColor(if (isWhite) OsmcSymbol.Paint.BLACK else OsmcSymbol.Paint.WHITE)
        val eighth = frame.height() / EIGHTHS
        val disc = WaymarkShapePainter.square(frame).apply { inset(eighth, eighth) }
        paint.style = Paint.Style.FILL
        paint.color = if (background.ground == OsmcSymbol.Ground.PLAIN) color else field
        canvas.drawRect(frame, paint)
        paint.color = color
        when (background.ground) {
            OsmcSymbol.Ground.PLAIN -> Unit
            OsmcSymbol.Ground.FRAME -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = eighth
                canvas.drawRect(RectF(frame).apply { inset(eighth, eighth) }, paint)
            }
            OsmcSymbol.Ground.CIRCLE -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = eighth
                canvas.drawOval(disc, paint)
            }
            OsmcSymbol.Ground.ROUND -> canvas.drawOval(disc, paint)
        }
    }

    /** [text] centered in [frame], set as it is measured: bidirectional text in its own order. */
    private fun drawText(canvas: Canvas, text: String, color: Int, frame: RectF) {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = TYPEFACE
            textSize = FONT_SIZE_DP * density
            textAlign = Paint.Align.LEFT
            this.color = color
        }
        val fits = frame.width() - 2 * (TEXT_PADDING_DP + FRAME_WIDTH_DP) * density
        val textWidth = textPaint.measureText(text)
        // Only a number of very wide characters, which the sign's width stops at its widest, is
        // squeezed to fit rather than cut.
        textPaint.textScaleX = if (textWidth > fits && textWidth > 0f) fits / textWidth else 1f
        val drawnWidth = textWidth * textPaint.textScaleX
        val capHeight = -textPaint.fontMetrics.ascent * CAP_HEIGHT_OF_ASCENT
        canvas.drawText(text, frame.centerX() - drawnWidth / 2, frame.centerY() + capHeight / 2, textPaint)
    }

    companion object {
        /** A sign's height in dp, and its width with no text. */
        const val SIDE_DP = WaymarkSign.SIDE.toFloat()

        /** The widest sign: as far as a tile's features reach past its edge, on either side. */
        const val MAXIMUM_WIDTH_DP = 48f
        const val FRAME_WIDTH_DP = 1.2f

        /** The pale rim around every sign, outside its frame. */
        const val EDGE_DP = 1f
        private const val EDGE_COLOR = 0xD9FFFFFF.toInt()
        private const val PAINT_BLACK = 0xFF000000.toInt()
        private const val PAINT_BLUE = 0xFF0833FF.toInt()
        private const val PAINT_BROWN = 0xFF96521C.toInt()
        private const val PAINT_GRAY = 0xFF808080.toInt()
        private const val PAINT_GREEN = 0xFF57AD00.toInt()
        private const val PAINT_ORANGE = 0xFFFFA305.toInt()
        private const val PAINT_PURPLE = 0xFFB30FBD.toInt()
        private const val PAINT_RED = 0xFFE0260D.toInt()
        private const val PAINT_WHITE = 0xFFFFFFFF.toInt()
        private const val PAINT_YELLOW = 0xFFE8E029.toInt()
        private const val TEXT_PADDING_DP = 2.5f
        private const val FONT_SIZE_DP = 7.5f
        private const val CAP_HEIGHT_OF_ASCENT = 0.7f
        private const val EIGHTHS = 8f
        private const val MEASURE_SCALE = 16f
        private const val CONDENSED_FAMILY = "sans-serif-condensed"
        private val TYPEFACE: Typeface = Typeface.create(CONDENSED_FAMILY, Typeface.BOLD)

        /** Measures text at a size of its own, so a sign is as wide at every density. */
        private val measurePaint = Paint().apply {
            typeface = TYPEFACE
            textSize = FONT_SIZE_DP * MEASURE_SCALE
        }

        /** The paints as Waymarked Trails mixes them, so a red-white-red here is the one hikers know. */
        fun paintColor(paint: OsmcSymbol.Paint): Int = when (paint) {
            OsmcSymbol.Paint.BLACK -> PAINT_BLACK
            OsmcSymbol.Paint.BLUE -> PAINT_BLUE
            OsmcSymbol.Paint.BROWN -> PAINT_BROWN
            OsmcSymbol.Paint.GRAY -> PAINT_GRAY
            OsmcSymbol.Paint.GREEN -> PAINT_GREEN
            OsmcSymbol.Paint.ORANGE -> PAINT_ORANGE
            OsmcSymbol.Paint.PURPLE -> PAINT_PURPLE
            OsmcSymbol.Paint.RED -> PAINT_RED
            OsmcSymbol.Paint.WHITE -> PAINT_WHITE
            OsmcSymbol.Paint.YELLOW -> PAINT_YELLOW
        }
    }
}
