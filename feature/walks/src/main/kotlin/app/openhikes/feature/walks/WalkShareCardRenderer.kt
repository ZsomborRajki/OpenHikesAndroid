package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Visual metric constants shared between the interactive Compose editor and the high-resolution
 * JPEG exporter so arranged cards export with identical proportions.
 */
object WalkShareCardMetrics {
    const val EXPORT_PIXEL_WIDTH = 1080
    const val JPEG_QUALITY = 90
    const val NATURAL_ROUTE_SIDE = 150f
    const val ROUTE_LINE_WIDTH = 4.5f
    const val ROUTE_OUTLINE_WIDTH_SHARE = 0.6f
    const val ROUTE_OUTLINE_OPACITY = 0.35f
    const val ROUTE_INSET_MULTIPLIER = 2f
    const val START_DOT_SHARE = 1.1f
    const val START_RING_SHARE = 0.3f
    const val START_RING_OPACITY = 0.4f
    const val CARD_PADDING = 14f
    const val CARD_CORNER_RADIUS = 20f
    const val BARE_PADDING = 6f
    const val BARE_SHADOW_RADIUS = 4f
    const val BARE_SHADOW_DY = 1f
    const val STATS_TITLE_MAX_WIDTH = 240f
    const val STATS_TITLE_SIZE = 15f
    const val STATS_SECTION_SPACING = 10f
    const val STATS_COLUMN_SPACING = 22f
    const val STATS_ROW_SPACING = 10f
    const val STATS_LABEL_SIZE = 10f
    const val STATS_LABEL_SPACING = 2f
    const val STATS_LABEL_TRACKING = 0.6f
    const val STATS_LABEL_OPACITY = 0.8f
    const val STATS_VALUE_SIZE = 26f
    const val WORDMARK_TEXT_SIZE = 15f
    const val WORDMARK_ICON_SIZE = 18f
    const val WORDMARK_ICON_SPACING = 6f
    const val WORDMARK_OPACITY = 0.92f
    const val WORDMARK_SHADOW_OPACITY = 0.5f
    const val WORDMARK_SHADOW_RADIUS = 3f
    const val WORDMARK_SHADOW_DY = 1f
    const val BACKING_OPACITY = WalkShareLayout.BACKING_OPACITY.toFloat()
    const val SHADOW_OPACITY = WalkShareLayout.SHADOW_OPACITY.toFloat()
    const val SELECTION_OUTLINE_RADIUS = 22f
    const val SELECTION_OUTLINE_WIDTH = 1.5f
    const val SELECTION_OUTLINE_DASH = 6f
    const val SELECTION_OUTLINE_GAP = 4f
    const val SELECTION_OUTLINE_OUTSET = 4f
}

/**
 * Self-contained snapshot required to render a walk share card JPEG off the main thread.
 */
data class WalkShareRenderInput(
    val photo: Bitmap,
    val figures: WalkShareFigures,
    val shape: WalkShareRouteShape,
    val tintColorArgb: Int,
    val layout: WalkShareLayout,
    val photoFrame: WalkSharePhotoFrame,
    val canvasSize: WalkShareSize,
    val distanceUnit: DistanceUnit,
    val statCaptions: Map<WalkShareStat, String>,
    val wordmarkText: String,
    val wordmarkIcon: Drawable? = null,
    val locale: Locale = Locale.getDefault(),
    val zoneId: ZoneId = ZoneId.systemDefault()
)

/**
 * Renders a shareable walk card directly to a `1080 px`-wide JPEG off the main thread using the
 * exact layout clamping, photo framing, route projection, and typography metrics of the editor.
 */
object WalkShareCardRenderer {
    private const val HALF_FACTOR = 2f

    fun renderJpeg(input: WalkShareRenderInput): ByteArray? {
        val bitmap = renderBitmap(input) ?: return null
        return try {
            val stream = ByteArrayOutputStream()
            val encoded = bitmap.compress(Bitmap.CompressFormat.JPEG, WalkShareCardMetrics.JPEG_QUALITY, stream)
            if (encoded) stream.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    fun renderBitmap(input: WalkShareRenderInput): Bitmap? {
        if (input.canvasSize.width <= 0.0 || input.canvasSize.height <= 0.0) return null
        val exportWidth = WalkShareCardMetrics.EXPORT_PIXEL_WIDTH
        val exportHeight = (exportWidth * (input.canvasSize.height / input.canvasSize.width))
            .roundToInt()
            .coerceAtLeast(1)
        val bitmap = createBitmap(exportWidth, exportHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)

        val exportSize = WalkShareSize(width = exportWidth.toDouble(), height = exportHeight.toDouble())
        val unit = WalkShareLayout.unit(exportSize).toFloat()

        drawPhotoLayer(canvas, input.photo, input.photoFrame, exportSize)
        drawRouteWidget(canvas, input, exportSize, unit)
        WalkShareStatsCanvasPainter.drawStatsWidget(canvas, input, exportSize, unit)
        drawWordmark(canvas, input.wordmarkText, input.wordmarkIcon, exportSize, unit)
        return bitmap
    }

    /**
     * Renders the route box alone onto a transparent bitmap at 1 px per logical unit for
     * deterministic rendering verification (e.g. confirming paused transfers are never drawn).
     */
    fun renderRouteBoxBitmap(
        shape: WalkShareRouteShape,
        style: WalkShareBoxStyle,
        colorArgb: Int,
        metric: Float = 1f
    ): Bitmap {
        val padding = boxPadding(style, metric)
        val side = WalkShareCardMetrics.NATURAL_ROUTE_SIDE * metric
        val total = ceil((side + padding * HALF_FACTOR).toDouble()).toInt().coerceAtLeast(1)
        val bitmap = createBitmap(total, total, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (style == WalkShareBoxStyle.CARD) {
            WalkShareStatsCanvasPainter.drawBacking(canvas, RectF(0f, 0f, total.toFloat(), total.toFloat()), metric)
        }
        drawRouteInRect(
            canvas = canvas,
            bounds = RectF(padding, padding, padding + side, padding + side),
            shape = shape,
            colorArgb = colorArgb,
            metric = metric,
            applyShadow = style == WalkShareBoxStyle.BARE
        )
        return bitmap
    }

    private fun drawPhotoLayer(canvas: Canvas, photo: Bitmap, frame: WalkSharePhotoFrame, exportSize: WalkShareSize) {
        val imageSize = WalkShareSize(width = photo.width.toDouble(), height = photo.height.toDouble())
        val clamped = frame.clamped(image = imageSize, canvas = exportSize)
        val drawn = clamped.drawnSize(image = imageSize, canvas = exportSize)
        val centerX = (exportSize.width / HALF_FACTOR + clamped.offset.dx * exportSize.width).toFloat()
        val centerY = (exportSize.height / HALF_FACTOR + clamped.offset.dy * exportSize.height).toFloat()
        val halfW = (drawn.width / HALF_FACTOR).toFloat()
        val halfH = (drawn.height / HALF_FACTOR).toFloat()
        val dest = RectF(centerX - halfW, centerY - halfH, centerX + halfW, centerY + halfH)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(photo, null, dest, paint)
    }

    private fun drawRouteWidget(canvas: Canvas, input: WalkShareRenderInput, exportSize: WalkShareSize, unit: Float) {
        val placement = input.layout.placement(WalkShareWidget.ROUTE)
        val style = input.layout.routeStyle
        val requestedMetric = unit * placement.scale.toFloat()
        val requestedTotal = WalkShareCardMetrics.NATURAL_ROUTE_SIDE * requestedMetric +
            boxPadding(style, requestedMetric) * HALF_FACTOR
        val fit = WalkShareLayout.fitFactor(
            WalkShareSize(width = requestedTotal.toDouble(), height = requestedTotal.toDouble()),
            exportSize
        )
        val metric = requestedMetric * fit.toFloat()
        val padding = boxPadding(style, metric)
        val side = WalkShareCardMetrics.NATURAL_ROUTE_SIDE * metric
        val totalSide = side + padding * HALF_FACTOR
        val boxSize = WalkShareSize(width = totalSide.toDouble(), height = totalSide.toDouble())
        val center = WalkShareLayout.clampedCenter(
            proposed = WalkSharePoint(
                x = placement.center.x * exportSize.width,
                y = placement.center.y * exportSize.height
            ),
            boxSize = boxSize,
            canvas = exportSize
        )
        val left = (center.x - totalSide / HALF_FACTOR).toFloat()
        val top = (center.y - totalSide / HALF_FACTOR).toFloat()
        val outerRect = RectF(left, top, left + totalSide, top + totalSide)

        if (style == WalkShareBoxStyle.CARD) {
            WalkShareStatsCanvasPainter.drawBacking(canvas, outerRect, metric)
        }
        val colorArgb = if (input.layout.lineColor == WalkShareLineColor.TRAIL) input.tintColorArgb else Color.WHITE
        drawRouteInRect(
            canvas = canvas,
            bounds = RectF(left + padding, top + padding, left + padding + side, top + padding + side),
            shape = input.shape,
            colorArgb = colorArgb,
            metric = metric,
            applyShadow = style == WalkShareBoxStyle.BARE
        )
    }

    private fun drawRouteInRect(
        canvas: Canvas,
        bounds: RectF,
        shape: WalkShareRouteShape,
        colorArgb: Int,
        metric: Float,
        applyShadow: Boolean
    ) {
        val lineWidth = WalkShareCardMetrics.ROUTE_LINE_WIDTH * metric
        val inset = lineWidth * WalkShareCardMetrics.ROUTE_INSET_MULTIPLIER
        val inner = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        if (inner.width() <= 0f || inner.height() <= 0f) return

        val walkedAnything = shape.walked.isNotEmpty()
        val outlinePaint = createRoutePaint(
            colorArgb = if (walkedAnything) {
                WalkShareStatsCanvasPainter.withAlpha(colorArgb, WalkShareCardMetrics.ROUTE_OUTLINE_OPACITY)
            } else {
                colorArgb
            },
            strokeWidth = if (walkedAnything) lineWidth * WalkShareCardMetrics.ROUTE_OUTLINE_WIDTH_SHARE else lineWidth,
            metric = metric,
            applyShadow = applyShadow
        )
        canvas.drawPath(buildRoutePath(shape.trail, inner), outlinePaint)

        if (walkedAnything) {
            val walkedPaint = createRoutePaint(colorArgb, lineWidth, metric, applyShadow)
            for (stretch in shape.walked) {
                canvas.drawPath(buildRoutePath(listOf(stretch), inner), walkedPaint)
            }
        }
        shape.trail.firstOrNull()?.firstOrNull()?.let { start ->
            drawStartDot(canvas, start, inner, colorArgb, lineWidth)
        }
    }

    private fun drawStartDot(canvas: Canvas, start: WalkSharePoint, inner: RectF, colorArgb: Int, lineWidth: Float) {
        val cx = inner.left + start.x.toFloat() * inner.width()
        val cy = inner.top + start.y.toFloat() * inner.height()
        val radius = lineWidth * WalkShareCardMetrics.START_DOT_SHARE
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colorArgb
        }
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = lineWidth * WalkShareCardMetrics.START_RING_SHARE
            color = WalkShareStatsCanvasPainter.withAlpha(Color.BLACK, WalkShareCardMetrics.START_RING_OPACITY)
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)
    }

    private fun buildRoutePath(lines: List<List<WalkSharePoint>>, inner: RectF): Path = Path().apply {
        for (line in lines) {
            if (line.size < 2) continue
            val first = line.first()
            moveTo(inner.left + first.x.toFloat() * inner.width(), inner.top + first.y.toFloat() * inner.height())
            for (index in 1 until line.size) {
                val point = line[index]
                lineTo(inner.left + point.x.toFloat() * inner.width(), inner.top + point.y.toFloat() * inner.height())
            }
        }
    }

    private fun drawWordmark(
        canvas: Canvas,
        wordmarkText: String,
        icon: Drawable?,
        exportSize: WalkShareSize,
        unit: Float
    ) {
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = WalkShareCardMetrics.WORDMARK_TEXT_SIZE * unit
            color = WalkShareStatsCanvasPainter.withAlpha(Color.WHITE, WalkShareCardMetrics.WORDMARK_OPACITY)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(
                WalkShareCardMetrics.WORDMARK_SHADOW_RADIUS * unit,
                0f,
                WalkShareCardMetrics.WORDMARK_SHADOW_DY * unit,
                WalkShareStatsCanvasPainter.withAlpha(Color.BLACK, WalkShareCardMetrics.WORDMARK_SHADOW_OPACITY)
            )
        }
        val iconSize = if (icon != null) (WalkShareCardMetrics.WORDMARK_ICON_SIZE * unit).roundToInt() else 0
        val iconGap = if (icon != null) WalkShareCardMetrics.WORDMARK_ICON_SPACING * unit else 0f
        val textWidth = textPaint.measureText(wordmarkText)
        val totalWidth = iconSize + iconGap + textWidth
        val centerY = (exportSize.height * (1.0 - WalkShareLayout.WORDMARK_BAND / HALF_FACTOR)).toFloat()
        val startX = (exportSize.width.toFloat() - totalWidth) / HALF_FACTOR

        if (icon != null && iconSize > 0) {
            val mutated = icon.mutate()
            mutated.setTint(WalkShareStatsCanvasPainter.withAlpha(Color.WHITE, WalkShareCardMetrics.WORDMARK_OPACITY))
            val left = startX.roundToInt()
            val top = (centerY - iconSize / HALF_FACTOR).roundToInt()
            mutated.bounds = Rect(left, top, left + iconSize, top + iconSize)
            mutated.draw(canvas)
        }
        val fm = textPaint.fontMetrics
        val baseline = centerY - (fm.ascent + fm.descent) / HALF_FACTOR
        canvas.drawText(wordmarkText, startX + iconSize + iconGap, baseline, textPaint)
    }

    private fun createRoutePaint(colorArgb: Int, strokeWidth: Float, metric: Float, applyShadow: Boolean): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorArgb
            if (applyShadow) {
                setShadowLayer(
                    WalkShareCardMetrics.BARE_SHADOW_RADIUS * metric,
                    0f,
                    WalkShareCardMetrics.BARE_SHADOW_DY * metric,
                    WalkShareStatsCanvasPainter.withAlpha(Color.BLACK, WalkShareCardMetrics.SHADOW_OPACITY)
                )
            }
        }

    private fun boxPadding(style: WalkShareBoxStyle, metric: Float): Float = when (style) {
        WalkShareBoxStyle.CARD -> WalkShareCardMetrics.CARD_PADDING * metric
        WalkShareBoxStyle.BARE -> WalkShareCardMetrics.BARE_PADDING * metric
    }
}
