package app.openhikes.feature.walks

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.fitFactor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What the boxes on a card are drawn from: the same for the editor and the export.
 *
 * @property tintArgb the hike's own color, for [app.openhikes.core.model.WalkShareLineColor.TRAIL].
 */
internal data class WalkShareBoxContent(
    val stats: WalkShareStatsContent,
    val route: WalkShareRouteShape,
    val elevation: WalkShareElevationShape,
    val layout: WalkShareLayout,
    val tintArgb: Int
)

/**
 * One box measured on the reference card (a card [WalkShareLayout.REFERENCE_WIDTH] wide, see
 * [WalkShareCardGeometry.referenceCanvas]) at its scale, shrunk to fit the card, and drawn from
 * there with its top left corner at the canvas's origin. The editor and the export scale the canvas
 * to their own size and draw the very same thing.
 *
 * @property metric the box's scale on the reference card, after it was shrunk to fit.
 * @property size the box's size on the reference card, its padding included.
 */
internal sealed interface WalkShareBoxDrawing {
    val widget: WalkShareWidget
    val metric: Float
    val size: WalkShareSize
    val style: WalkShareBoxStyle

    /**
     * Draws the box, on a card backing [backingOpacity] dark when it has one — see
     * [WalkShareCardGeometry.backingOpacity].
     */
    fun draw(canvas: Canvas, backingOpacity: Float)

    class Stats(val layout: WalkShareStatsLayout) : WalkShareBoxDrawing {
        override val widget = WalkShareWidget.STATS
        override val metric = layout.metric
        override val size = layout.size
        override val style = layout.style

        override fun draw(canvas: Canvas, backingOpacity: Float) {
            drawBacking(canvas, size, metric, style, backingOpacity)
            layout.draw(canvas)
        }
    }

    class Route(
        override val metric: Float,
        override val style: WalkShareBoxStyle,
        private val shape: WalkShareRouteShape,
        private val colors: WalkShareTrailColors
    ) : WalkShareBoxDrawing {
        override val widget = WalkShareWidget.ROUTE
        override val size = naturalSize(widget, style, metric)

        override fun draw(canvas: Canvas, backingOpacity: Float) {
            drawBacking(canvas, size, metric, style, backingOpacity)
            val padding = WalkShareCardRenderer.boxPadding(style, metric)
            val side = WalkShareCardMetrics.NATURAL_ROUTE_SIDE * metric
            val inset = WalkShareCardMetrics.ROUTE_LINE_WIDTH * metric * WalkShareCardMetrics.ROUTE_INSET_MULTIPLIER
            val inner = RectF(padding + inset, padding + inset, padding + side - inset, padding + side - inset)
            if (inner.width() <= 0f || inner.height() <= 0f) return
            WalkShareTrailPainter.draw(
                canvas = canvas,
                trail = placed(shape.trail, inner),
                walked = placed(shape.walked, inner),
                colors = colors,
                stroke = WalkShareTrailStroke.Route,
                metric = metric
            )
        }
    }

    /**
     * The trail's heights as a line over a faint fill, firm along the stretches the walk covered, or
     * firm throughout when there are none to mark, as the route box draws its line. Each walked run
     * is a line of its own, so a pause or a gap between GPX segments is a gap here too.
     */
    class Elevation(
        override val metric: Float,
        override val style: WalkShareBoxStyle,
        private val shape: WalkShareElevationShape,
        private val colors: WalkShareTrailColors
    ) : WalkShareBoxDrawing {
        override val widget = WalkShareWidget.ELEVATION
        override val size = naturalSize(widget, style, metric)

        override fun draw(canvas: Canvas, backingOpacity: Float) {
            drawBacking(canvas, size, metric, style, backingOpacity)
            val padding = WalkShareCardRenderer.boxPadding(style, metric)
            val width = WalkShareCardMetrics.ELEVATION_WIDTH * metric
            val height = WalkShareCardMetrics.ELEVATION_HEIGHT * metric
            val line = WalkShareCardMetrics.ELEVATION_LINE_WIDTH * metric
            val headroom = line * WalkShareCardMetrics.ELEVATION_HEADROOM
            val box = RectF(padding + line, padding + headroom, padding + width - line, padding + height - headroom)
            if (box.width() <= 0f || box.height() <= 0f) return
            val floor = padding + height
            val lines = placed(shape.profile, box)
            val profile = linesPath(lines)
            val ground = groundPath(lines, floor)
            if (shape.walked.isEmpty()) {
                paint(canvas, profile, ground, WalkShareCardMetrics.ELEVATION_FILL_OPACITY, 1f)
                return
            }
            paint(
                canvas,
                profile,
                ground,
                WalkShareCardMetrics.ELEVATION_FAINT_FILL_OPACITY,
                WalkShareCardMetrics.ELEVATION_FAINT_OPACITY
            )
            for (range in shape.walked) {
                canvas.withClip(
                    box.left + (range.start * box.width()).toFloat(),
                    padding,
                    box.left + (range.endInclusive * box.width()).toFloat(),
                    floor
                ) {
                    paint(this, profile, ground, WalkShareCardMetrics.ELEVATION_FILL_OPACITY, 1f)
                }
            }
        }

        private fun paint(canvas: Canvas, profile: Path, ground: Path, fill: Float, opacity: Float) {
            val line = WalkShareCardMetrics.ELEVATION_LINE_WIDTH * metric
            val edge = WalkShareCardMetrics.ROUTE_CASING_WIDTH * metric
            canvas.drawPath(ground, fillPaint(scaledAlpha(colors.lineArgb, fill)))
            canvas.drawPath(profile, strokePaint(scaledAlpha(colors.casingArgb, opacity), line + edge * 2f))
            canvas.drawPath(profile, strokePaint(scaledAlpha(colors.lineArgb, opacity), line))
        }

        companion object {
            /**
             * The ground under each of [runs], down to [floor]: one closed shape a run, from the
             * floor under its first point, along it, and down to the floor under its last.
             */
            fun groundPath(runs: List<List<WalkSharePoint>>, floor: Float): Path = Path().apply {
                for (run in runs) {
                    if (run.size < 2) continue
                    moveTo(run.first().x.toFloat(), floor)
                    for (point in run) lineTo(point.x.toFloat(), point.y.toFloat())
                    lineTo(run.last().x.toFloat(), floor)
                    close()
                }
            }
        }
    }

    companion object {
        /** The box's size at [metric] on the reference card, its padding included. */
        fun naturalSize(widget: WalkShareWidget, style: WalkShareBoxStyle, metric: Float): WalkShareSize {
            val padding = WalkShareCardRenderer.boxPadding(style, metric) * 2f
            return when (widget) {
                WalkShareWidget.ROUTE -> {
                    val side = (WalkShareCardMetrics.NATURAL_ROUTE_SIDE * metric + padding).toDouble()
                    WalkShareSize(width = side, height = side)
                }
                WalkShareWidget.ELEVATION -> WalkShareSize(
                    width = (WalkShareCardMetrics.ELEVATION_WIDTH * metric + padding).toDouble(),
                    height = (WalkShareCardMetrics.ELEVATION_HEIGHT * metric + padding).toDouble()
                )
                WalkShareWidget.STATS -> error("The figures box is measured from its text")
            }
        }
    }
}

/**
 * The card's geometry in reference units, and the boxes measured on it. Both the editor and the
 * export draw from here.
 */
internal object WalkShareCardGeometry {
    /** A card of [format] [WalkShareLayout.REFERENCE_WIDTH] wide, which every box is measured on. */
    fun referenceCanvas(format: WalkShareFormat): WalkShareSize = WalkShareSize(
        width = WalkShareLayout.REFERENCE_WIDTH,
        height = WalkShareLayout.REFERENCE_WIDTH / format.aspect
    )

    /** [widget] measured at [scale] on a reference card of [canvas], shrunk to fit inside its margins. */
    fun measure(
        widget: WalkShareWidget,
        content: WalkShareBoxContent,
        scale: Float,
        canvas: WalkShareSize
    ): WalkShareBoxDrawing {
        val layout = content.layout
        val style = layout.style(widget)
        if (widget == WalkShareWidget.STATS) {
            return WalkShareBoxDrawing.Stats(WalkShareStatsLayout.fitted(content.stats, style, scale, canvas))
        }
        val fit = WalkShareLayout.fitFactor(WalkShareBoxDrawing.naturalSize(widget, style, scale), canvas)
        val metric = scale * fit.toFloat()
        val colors = WalkShareTrailColors(
            lineArgb = WalkShareLineColors.lineArgb(layout.lineColor, content.tintArgb),
            casingArgb = WalkShareLineColors.casingArgb(layout.lineColor)
        )
        return when (widget) {
            WalkShareWidget.ROUTE -> WalkShareBoxDrawing.Route(metric, style, content.route, colors)
            else -> WalkShareBoxDrawing.Elevation(metric, style, content.elevation, colors)
        }
    }

    /**
     * How dark the card backing of the box drawn at [frame] on a card of [canvas] is. The figures are
     * white text, and their backing is as dark as the picture under them needs (see
     * [WalkShareLayout.Companion.backingOpacity]); the route and the profile are lines with a casing
     * of their own, and keep the light tint on any picture, as a card does whose picture has not
     * been read.
     */
    fun backingOpacity(
        widget: WalkShareWidget,
        frame: WalkShareRect,
        ground: WalkShareGround?,
        photoFrame: WalkSharePhotoFrame,
        pictureSize: WalkShareSize,
        canvas: WalkShareSize
    ): Float {
        if (widget != WalkShareWidget.STATS || ground == null) return WalkShareLayout.BACKING_OPACITY.toFloat()
        val share = photoFrame.clamped(image = pictureSize, canvas = canvas).share(frame, pictureSize, canvas)
        return WalkShareLayout.backingOpacity(ground.brightest(share)).toFloat()
    }
}

/**
 * The fixed signature along the card's bottom edge: the app's icon, then its name. The icon rather
 * than a hiking figure, which is any hiking app's: the picture leaves the app, and the icon is what
 * somebody who sees it would look for.
 */
internal object WalkShareWordmarkPainter {
    /** How much of the band along the bottom the signature may take, the rest left above and below it. */
    private const val SIGNATURE_SHARE = 0.7
    private const val HALF = 2f
    private const val SEMIBOLD = 600

    /**
     * The signature's length on a reference card of [canvas]: 1, unless that would stand it taller
     * than [SIGNATURE_SHARE] of the band kept for it, as on a square card, whose band is shorter.
     */
    fun signatureUnit(canvas: WalkShareSize): Float {
        val room = canvas.height * WalkShareLayout.WORDMARK_BAND * SIGNATURE_SHARE
        return min(1.0, room / WalkShareCardMetrics.WORDMARK_ICON_SIZE).toFloat()
    }

    /**
     * Draws the signature centered in the band along the bottom of a reference [card], on a canvas
     * scaled [pixelScale] pixels to a reference unit.
     */
    fun draw(canvas: Canvas, icon: Drawable?, name: String, card: WalkShareSize, pixelScale: Float) {
        val unit = signatureUnit(card)
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            textSize = WalkShareCardMetrics.WORDMARK_TEXT_SIZE * unit
            color = withAlpha(Color.WHITE, WalkShareCardMetrics.WORDMARK_OPACITY)
            typeface = Typeface.create(Typeface.DEFAULT, SEMIBOLD, false)
            setShadowLayer(
                WalkShareCardMetrics.WORDMARK_SHADOW_RADIUS * unit,
                0f,
                WalkShareCardMetrics.WORDMARK_SHADOW_DY * unit,
                withAlpha(Color.BLACK, WalkShareCardMetrics.WORDMARK_SHADOW_OPACITY)
            )
        }
        val iconSide = if (icon != null) WalkShareCardMetrics.WORDMARK_ICON_SIZE * unit else 0f
        val gap = if (icon != null) WalkShareCardMetrics.WORDMARK_ICON_SPACING * unit else 0f
        val total = iconSide + gap + text.measureText(name)
        val centerY = (card.height * (1.0 - WalkShareLayout.WORDMARK_BAND / 2.0)).toFloat()
        val left = (card.width.toFloat() - total) / HALF
        if (icon != null) {
            val bounds = RectF(left, centerY - iconSide / HALF, left + iconSide, centerY + iconSide / HALF)
            drawIcon(canvas, icon, bounds, unit, pixelScale)
        }
        val metrics = text.fontMetrics
        canvas.drawText(name, left + iconSide + gap, centerY - (metrics.ascent + metrics.descent) / HALF, text)
    }

    /**
     * The icon, given the pixels it will cover as its bounds and drawn on a canvas scaled back to
     * the reference card: a drawable draws itself at the size it is given, which on the reference
     * card is a fraction of those pixels on the picture that is sent and several times them on a
     * small preview. The launcher's mark reduces itself to its bounds, so bounds larger than the
     * pixels would leave the canvas to reduce it again in one long step.
     */
    private fun drawIcon(canvas: Canvas, icon: Drawable, bounds: RectF, unit: Float, pixelScale: Float) {
        val pixelWidth = max(1, (bounds.width() * pixelScale).roundToInt())
        val pixelHeight = max(1, (bounds.height() * pixelScale).roundToInt())
        canvas.withTranslation(bounds.left, bounds.top) {
            scale(bounds.width() / pixelWidth, bounds.height() / pixelHeight)
            icon.setBounds(0, 0, pixelWidth, pixelHeight)
            icon.draw(this)
        }
        val corner = WalkShareCardMetrics.WORDMARK_ICON_CORNER * unit
        val hairline = WalkShareCardMetrics.WORDMARK_ICON_EDGE_WIDTH * unit
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = hairline
            color = withAlpha(Color.WHITE, WalkShareCardMetrics.WORDMARK_ICON_EDGE_OPACITY)
        }
        val inset = hairline / HALF
        canvas.drawRoundRect(
            RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset),
            corner,
            corner,
            edge
        )
    }
}

/** A card backing behind a box of [size] at [metric], [opacity] dark, when [style] has one. */
internal fun drawBacking(canvas: Canvas, size: WalkShareSize, metric: Float, style: WalkShareBoxStyle, opacity: Float) {
    if (style != WalkShareBoxStyle.CARD) return
    val radius = WalkShareCardMetrics.CARD_CORNER_RADIUS * metric
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(Color.BLACK, opacity) }
    canvas.drawRoundRect(RectF(0f, 0f, size.width.toFloat(), size.height.toFloat()), radius, radius, paint)
    val hairline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = max(HAIRLINE_FLOOR, WalkShareCardMetrics.CARD_HAIRLINE_WIDTH * metric)
        color = withAlpha(Color.WHITE, WalkShareCardMetrics.CARD_HAIRLINE_OPACITY)
    }
    val inset = hairline.strokeWidth / 2f
    canvas.drawRoundRect(
        RectF(inset, inset, size.width.toFloat() - inset, size.height.toFloat() - inset),
        radius - inset,
        radius - inset,
        hairline
    )
}

private const val HAIRLINE_FLOOR = 0.5f

private fun placed(lines: List<List<WalkSharePoint>>, inner: RectF): List<List<WalkSharePoint>> = lines.map { line ->
    line.map { point ->
        WalkSharePoint(x = inner.left + point.x * inner.width(), y = inner.top + point.y * inner.height())
    }
}

private fun linesPath(lines: List<List<WalkSharePoint>>): Path = Path().apply {
    for (line in lines) {
        if (line.size < 2) continue
        moveTo(line.first().x.toFloat(), line.first().y.toFloat())
        for (index in 1 until line.size) lineTo(line[index].x.toFloat(), line[index].y.toFloat())
    }
}

private fun strokePaint(argb: Int, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = width
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = argb
}

private fun fillPaint(argb: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb }

private fun scaledAlpha(argb: Int, opacity: Float): Int = withAlpha(argb, Color.alpha(argb) / MAX_CHANNEL * opacity)

private const val MAX_CHANNEL = 255f
