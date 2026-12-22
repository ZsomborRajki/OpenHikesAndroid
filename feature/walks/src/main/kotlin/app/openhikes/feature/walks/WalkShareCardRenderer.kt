package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withScale
import androidx.core.graphics.withTranslation
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareScrim
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.drawnCenter
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.Locale
import kotlin.math.ceil

/**
 * Visual metric constants shared between the interactive Compose editor and the high-resolution
 * JPEG exporter so arranged cards export with identical proportions.
 */
object WalkShareCardMetrics {
    const val JPEG_QUALITY = 90
    const val NATURAL_ROUTE_SIDE = 150f
    const val ROUTE_LINE_WIDTH = 4.5f
    const val ROUTE_CASING_WIDTH = 1.2f
    const val ROUTE_OUTLINE_WIDTH_SHARE = 0.6f
    const val ROUTE_OUTLINE_OPACITY = 0.4f
    const val ROUTE_INSET_MULTIPLIER = 2f
    const val ROUTE_MARK_SHARE = 1.1f
    const val ROUTE_MARK_RING_SHARE = 1.25f
    const val ELEVATION_WIDTH = 176f
    const val ELEVATION_HEIGHT = 60f
    const val ELEVATION_LINE_WIDTH = 3f

    /** The room kept above the highest point and under the lowest, in line widths. */
    const val ELEVATION_HEADROOM = 1.5f
    const val ELEVATION_FILL_OPACITY = 0.3f
    const val ELEVATION_FAINT_OPACITY = 0.4f
    const val ELEVATION_FAINT_FILL_OPACITY = 0.12f
    const val CARD_PADDING = 14f
    const val CARD_CORNER_RADIUS = 18f
    const val CARD_HAIRLINE_WIDTH = 0.75f
    const val CARD_HAIRLINE_OPACITY = 0.22f
    const val BARE_PADDING = 6f
    const val BARE_SHADOW_RADIUS = 3f
    const val BARE_SHADOW_DY = 1f
    const val STATS_TITLE_SIZE = 24f
    const val STATS_DATE_SIZE = 13f
    const val STATS_DATE_OPACITY = 0.85f
    const val STATS_DATE_SPACING = 3f
    const val STATS_COLUMN_SPACING = 18f
    const val STATS_ROW_SPACING = 9f
    const val STATS_LABEL_SIZE = 9.5f
    const val STATS_LABEL_SPACING = 2f
    const val STATS_LABEL_TRACKING = 0.6f
    const val STATS_LABEL_OPACITY = 0.8f
    const val STATS_NUMBER_SIZE = 21f
    const val STATS_UNIT_SIZE = 12.5f
    const val STATS_UNIT_OPACITY = 0.85f
    const val WORDMARK_TEXT_SIZE = 15f
    const val WORDMARK_ICON_SIZE = 26f
    const val WORDMARK_ICON_SPACING = 8f
    const val WORDMARK_ICON_CORNER = 6f
    const val WORDMARK_ICON_EDGE_WIDTH = 0.5f
    const val WORDMARK_ICON_EDGE_OPACITY = 0.3f
    const val WORDMARK_OPACITY = 0.92f
    const val WORDMARK_SHADOW_OPACITY = 0.5f
    const val WORDMARK_SHADOW_RADIUS = 3f
    const val WORDMARK_SHADOW_DY = 1f
    const val SHADOW_OPACITY = WalkShareLayout.SHADOW_OPACITY.toFloat()
    const val SELECTION_OUTLINE_RADIUS = 22f
    const val SELECTION_OUTLINE_WIDTH = 1.5f
    const val SELECTION_OUTLINE_DASH = 6f
    const val SELECTION_OUTLINE_GAP = 4f
    const val SELECTION_OUTLINE_OUTSET = 4f
}

/**
 * Self-contained snapshot required to render a walk share card JPEG off the main thread.
 *
 * The card's shape is [WalkShareLayout.format]: the picture comes out [WalkShareFormat.PIXEL_WIDTH]
 * pixels wide at that shape's height, whatever the device it was arranged on.
 *
 * @property untitledHike what the card calls a hike that has no title of its own.
 * @property showsRoute false when the picture is the trail's map, which already draws the trail.
 * @property ground how bright [photo] is, which the figures' card backing is darkened for, or `null`
 *   for a picture that was not read.
 * @property mapCredit the credit a real map picture carries, printed over everything, or `null`.
 */
data class WalkShareRenderInput(
    val photo: Bitmap,
    val figures: WalkShareFigures,
    val shape: WalkShareRouteShape,
    val tintColorArgb: Int,
    val layout: WalkShareLayout,
    val photoFrame: WalkSharePhotoFrame,
    val distanceUnit: DistanceUnit,
    val statCaptions: Map<WalkShareStat, String>,
    val untitledHike: String,
    val wordmarkText: String,
    val wordmarkIcon: Drawable? = null,
    val showsRoute: Boolean = true,
    val elevation: WalkShareElevationShape = WalkShareElevationShape.Empty,
    val ground: WalkShareGround? = null,
    val mapCredit: String? = null,
    val locale: Locale = Locale.getDefault(),
    val zoneId: ZoneId = ZoneId.systemDefault()
)

/**
 * Renders a shareable walk card to a JPEG off the main thread using the exact layout clamping,
 * photo framing, scrim, route projection, and typography metrics of the editor.
 */
object WalkShareCardRenderer {
    private const val HALF_FACTOR = 2f

    fun renderJpeg(input: WalkShareRenderInput): ByteArray? {
        val bitmap = renderBitmap(input)
        return try {
            val stream = ByteArrayOutputStream()
            val encoded = bitmap.compress(Bitmap.CompressFormat.JPEG, WalkShareCardMetrics.JPEG_QUALITY, stream)
            if (encoded) stream.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    fun renderBitmap(input: WalkShareRenderInput): Bitmap {
        val exportWidth = WalkShareFormat.PIXEL_WIDTH
        val exportHeight = input.layout.format.pixelHeight
        val bitmap = createBitmap(exportWidth, exportHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)

        val exportSize = WalkShareSize(width = exportWidth.toDouble(), height = exportHeight.toDouble())
        drawPhotoLayer(canvas, input.photo, input.photoFrame, exportSize)

        // Everything over the picture is drawn on the reference card, as the editor draws it.
        val card = WalkShareCardGeometry.referenceCanvas(input.layout.format)
        val pixelScale = (exportSize.width / card.width).toFloat()
        canvas.withScale(pixelScale, pixelScale) {
            drawOverPicture(this, input, card)
            WalkShareWordmarkPainter.draw(this, input.wordmarkIcon, input.wordmarkText, card, pixelScale)
            input.mapCredit?.let { credit -> WalkShareMapCreditPainter.draw(this, credit, card) }
        }
        return bitmap
    }

    /** The scrim and the boxes, drawn on [canvas] scaled to the reference [card]. */
    private fun drawOverPicture(canvas: Canvas, input: WalkShareRenderInput, card: WalkShareSize) {
        val content = WalkShareBoxContent(
            stats = WalkShareFormatting.statsContent(
                figures = input.figures,
                layout = input.layout,
                unit = input.distanceUnit,
                untitledHike = input.untitledHike,
                captionFor = { stat -> input.statCaptions[stat] ?: stat.rawValue },
                fullNameFor = { stat -> input.statCaptions[stat] ?: stat.rawValue },
                locale = input.locale,
                zoneId = input.zoneId
            ),
            route = input.shape,
            elevation = input.elevation,
            layout = input.layout,
            tintArgb = input.tintColorArgb
        )
        val available = WalkShareBoxes.availableBoxes(
            hasRoute = input.showsRoute && input.shape.trail.isNotEmpty(),
            hasElevation = !input.elevation.isEmpty
        )
        val boxes = input.layout.shownBoxes(available).map { widget ->
            val placement = input.layout.placement(widget)
            val drawing = WalkShareCardGeometry.measure(widget, content, placement.scale.toFloat(), card)
            val center = WalkShareLayout.drawnCenter(placement.center, drawing.size, card)
            drawing to WalkShareRect.centered(center, drawing.size)
        }
        boxes.firstOrNull { (drawing, _) -> drawing.widget == WalkShareWidget.STATS }
            ?.takeIf { (drawing, _) -> drawing.style == WalkShareBoxStyle.BARE }
            ?.let { (_, frame) -> drawScrim(canvas, WalkShareScrim.under(frame, card)) }
        val pictureSize = WalkShareSize(width = input.photo.width.toDouble(), height = input.photo.height.toDouble())
        for ((drawing, frame) in boxes) {
            val opacity = WalkShareCardGeometry.backingOpacity(
                widget = drawing.widget,
                frame = frame,
                ground = input.ground,
                photoFrame = input.photoFrame,
                pictureSize = pictureSize,
                canvas = card
            )
            canvas.withTranslation(frame.minX.toFloat(), frame.minY.toFloat()) { drawing.draw(this, opacity) }
        }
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
        val drawing = WalkShareBoxDrawing.Route(
            metric = metric,
            style = style,
            shape = shape,
            colors = WalkShareTrailColors(
                lineArgb = colorArgb,
                casingArgb = withAlpha(Color.BLACK, WalkShareLineColors.DARK_CASING_OPACITY)
            )
        )
        val total = ceil(drawing.size.width).toInt().coerceAtLeast(1)
        val bitmap = createBitmap(total, total, Bitmap.Config.ARGB_8888)
        drawing.draw(Canvas(bitmap), WalkShareLayout.BACKING_OPACITY.toFloat())
        return bitmap
    }

    /**
     * Renders the elevation box alone onto a transparent bitmap at 1 px per logical unit, for
     * verifying that a pause or a gap between GPX segments is never drawn across.
     */
    fun renderElevationBoxBitmap(shape: WalkShareElevationShape, colorArgb: Int, metric: Float = 1f): Bitmap {
        val drawing = WalkShareBoxDrawing.Elevation(
            metric = metric,
            style = WalkShareBoxStyle.BARE,
            shape = shape,
            colors = WalkShareTrailColors(
                lineArgb = colorArgb,
                casingArgb = withAlpha(Color.BLACK, WalkShareLineColors.DARK_CASING_OPACITY)
            )
        )
        val bitmap = createBitmap(
            ceil(drawing.size.width).toInt().coerceAtLeast(1),
            ceil(drawing.size.height).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        drawing.draw(Canvas(bitmap), WalkShareLayout.BACKING_OPACITY.toFloat())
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

    /** The darkening under bare figures, from the same stops the editor draws — see [WalkShareScrim]. */
    private fun drawScrim(canvas: Canvas, scrim: WalkShareScrim) {
        val stops = scrim.stops()
        if (stops.size < 2) return
        val band = scrim.band
        val gradient = LinearGradient(
            0f,
            band.minY.toFloat(),
            0f,
            band.maxY.toFloat(),
            stops.map { withAlpha(Color.BLACK, it.alpha.toFloat()) }.toIntArray(),
            stops.map { it.location.toFloat() }.toFloatArray(),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(
            band.minX.toFloat(),
            band.minY.toFloat(),
            band.maxX.toFloat(),
            band.maxY.toFloat(),
            Paint().apply { shader = gradient }
        )
    }

    internal fun boxPadding(style: WalkShareBoxStyle, metric: Float): Float = when (style) {
        WalkShareBoxStyle.CARD -> WalkShareCardMetrics.CARD_PADDING * metric
        WalkShareBoxStyle.BARE -> WalkShareCardMetrics.BARE_PADDING * metric
    }
}
