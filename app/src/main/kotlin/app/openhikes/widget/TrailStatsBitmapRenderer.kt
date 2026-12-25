package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.ColorInt
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.model.TrailWidgetPosition
import kotlin.math.ceil
import kotlin.math.max

/**
 * Draws the pictures of the Trail Stats widget: the narrow map panel, the route's elevation profile
 * and the bar. A widget is `RemoteViews`, which has no canvas of its own, so they are bitmaps,
 * drawn off the main thread in the Glance session like [TrailWidgetBitmapRenderer]'s.
 *
 * **No theme color is drawn into a bitmap.** The launcher colors the widget's background and text
 * from color resources each time it lays the widget out, so they follow a switch to dark at sunset
 * or a new wallpaper's palette with no redraw. A bitmap cannot: a color drawn into one stays. So
 * what takes a theme color is drawn as a mask, a white shape whose alpha is all it says, and the
 * widget tints it with a theme color the launcher resolves the same way ([renderPanelField],
 * [renderBarTrack]). The rest are the hike's own color or white on nothing at all, over whatever
 * the launcher puts under them ([renderPanelLine], [renderProfile], [renderBarFill]).
 *
 * See-through pixels are drawn differently on different machines, so the Compose preview card lays
 * the same layers over its ground with [flatten] before it shows them, and a screenshot holds still.
 */
internal object TrailStatsBitmapRenderer {
    /**
     * The panel's tonal field as a mask: [innerCornerRadiusPx] rounds the one corner that faces the
     * figures, the bottom-start corner of the large size's panel; the widget's own rounding clips
     * the rest.
     */
    fun renderPanelField(widthPx: Int, heightPx: Int, innerCornerRadiusPx: Float): Bitmap {
        val width = widthPx.coerceAtLeast(MIN_BITMAP_PX)
        val height = heightPx.coerceAtLeast(MIN_BITMAP_PX)
        val bitmap = createBitmap(width, height)
        Canvas(
            bitmap
        ).drawPath(panelShape(width.toFloat(), height.toFloat(), innerCornerRadiusPx), fillPaint(Color.WHITE))
        return bitmap
    }

    /**
     * The trail's line on the panel, its paused stretches and the hiker's fix, fitted on nothing to
     * the panel under its top [topPx], [insetPx] in from every side of that box: the panel's
     * temperature stands in the band above it ([TrailStatsLayout.panelLineTopDp]).
     *
     * Trail lines have a border that contrasts with their tint across both light and dark fields.
     * The launcher can change the field without redrawing this bitmap.
     */
    @Suppress("LongParameterList")
    fun renderPanelLine(
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int>,
        liveFix: GeoCoordinate?,
        @ColorInt tintColorArgb: Int,
        widthPx: Int,
        heightPx: Int,
        lineWidthPx: Float,
        insetPx: Float,
        topPx: Float = 0f,
        markEnds: Boolean = false,
        position: TrailWidgetPosition? = null
    ): Bitmap {
        val width = widthPx.coerceAtLeast(MIN_BITMAP_PX)
        val height = heightPx.coerceAtLeast(MIN_BITMAP_PX)
        val bitmap = createBitmap(width, height)
        // Whole rows, so the line's box starts on a pixel's edge.
        val top = ceil(topPx.coerceAtLeast(0f)).toInt().coerceAtMost(height)
        val canvas = Canvas(bitmap)
        canvas.translate(0f, top.toFloat())
        TrailWidgetBitmapRenderer.drawLine(
            canvas = canvas,
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            tintColorArgb = tintColorArgb,
            lineWidthPx = lineWidthPx,
            widthPx = width,
            heightPx = height - top,
            insetPx = insetPx,
            casingArgb = if (markEnds) trailCasing(tintColorArgb) else null,
            markEnds = markEnds,
            position = position
        )
        return bitmap
    }

    /**
     * The route's elevation profile: each walked piece of the route a line of its own with a
     * see-through fill under it, and the hiker's mark where the profile has a position. A pause or
     * a lift between two pieces is a gap, never a slope, as the route's climb counts none there.
     */
    fun renderProfile(
        profile: TrailStatsProfile,
        @ColorInt tintColorArgb: Int,
        widthPx: Int,
        heightPx: Int,
        density: Float
    ): Bitmap {
        val width = widthPx.coerceAtLeast(MIN_BITMAP_PX)
        val height = heightPx.coerceAtLeast(MIN_BITMAP_PX)
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val tint = opaque(tintColorArgb)
        val geometry = ProfileGeometry(profile, width.toFloat(), height.toFloat(), density)
        val fill = fillPaint(withAlpha(tint, FILL_ALPHA))
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = LINE_WIDTH_DP * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        for (run in profile.runs) {
            val xs = run.map(geometry::x)
            val ys = run.map(geometry::y)
            if (xs.isEmpty()) continue
            val area = Path().apply {
                moveTo(xs.first(), height.toFloat())
                xs.indices.forEach { lineTo(xs[it], ys[it]) }
                lineTo(xs.last(), height.toFloat())
                close()
            }
            canvas.drawPath(area, fill)
            val stroke = Path().apply {
                moveTo(xs.first(), ys.first())
                // A piece too short for a second height is still drawn: the round cap makes a dot of it.
                if (xs.size == 1) lineTo(xs.first(), ys.first())
                for (index in 1 until xs.size) lineTo(xs[index], ys[index])
            }
            canvas.drawPath(stroke, line)
        }
        profile.position?.let { position -> drawMark(canvas, geometry, position, tint, density) }
        return bitmap
    }

    /** The bar's track as a mask, at the share of the color the widget tints it with that it shows. */
    fun renderBarTrack(widthPx: Int, heightPx: Int): Bitmap = TrailWidgetBitmapRenderer.renderProgressBarBitmap(
        fraction = 0.0,
        tintColorArgb = Color.TRANSPARENT,
        trackColorArgb = withAlpha(Color.WHITE, TRACK_ALPHA),
        widthPx = widthPx,
        heightPx = heightPx
    )

    /** How much of the bar is done, in the hike's color, on nothing: it lies over [renderBarTrack]. */
    fun renderBarFill(fraction: Double, @ColorInt tintColorArgb: Int, widthPx: Int, heightPx: Int): Bitmap =
        TrailWidgetBitmapRenderer.renderProgressBarBitmap(
            fraction = fraction,
            tintColorArgb = opaque(tintColorArgb),
            trackColorArgb = Color.TRANSPARENT,
            widthPx = widthPx,
            heightPx = heightPx
        )

    /**
     * One of the pictures a part is built from, with the color a mask is tinted with, or `null` for
     * none. It fills the part, or lies [topPx] down it at its own height, as wide as the part.
     */
    class Layer(val bitmap: Bitmap, @ColorInt val tintArgb: Int? = null, val topPx: Int? = null)

    /**
     * [layers], bottom first, laid over an opaque [groundArgb] as the launcher lays them over the
     * widget's background, each mask tinted as the launcher tints it. The result is opaque.
     *
     * Blended here in whole numbers, pixel by pixel, rather than drawn with a canvas: a canvas
     * rounds a see-through pixel differently from one machine to the next, and the screenshots
     * this lays out must come out the same on every one.
     */
    fun flatten(@ColorInt groundArgb: Int, layers: List<Layer>): Bitmap {
        val width = layers.maxOfOrNull { it.bitmap.width } ?: MIN_BITMAP_PX
        val height = layers.maxOfOrNull { it.bitmap.height } ?: MIN_BITMAP_PX
        val out = IntArray(width * height) { opaque(groundArgb) }
        val pixels = IntArray(width * height)
        for (layer in layers) {
            val top = layer.topPx ?: 0
            val layerHeight = if (layer.topPx == null) height else layer.bitmap.height
            val source = if (layer.bitmap.width == width && layer.bitmap.height == layerHeight) {
                layer.bitmap
            } else {
                layer.bitmap.scale(width, layerHeight, filter = false)
            }
            val rows = minOf(layerHeight, height - top)
            source.getPixels(pixels, 0, width, 0, 0, width, rows)
            val tint = layer.tintArgb
            for (index in 0 until rows * width) {
                val pixel = pixels[index]
                val at = top * width + index
                // As an `ImageView`'s color filter tints: the tint, wherever the mask is, as much as it is.
                out[at] =
                    blendOver(if (tint == null) pixel else (pixel and OPAQUE_MASK) or (tint and RGB_MASK), out[at])
            }
        }
        val bitmap = createBitmap(width, height)
        bitmap.setPixels(out, 0, width, 0, 0, width, height)
        return bitmap
    }

    /**
     * The hiker: a dot on the line, ringed in white, with a hairline down to the foot of the
     * profile so the eye finds how far along they are.
     */
    private fun drawMark(
        canvas: Canvas,
        geometry: ProfileGeometry,
        position: Double,
        @ColorInt tint: Int,
        density: Float
    ) {
        val x = geometry.xAt(position)
        val y = geometry.yAt(position)
        val drop = Paint().apply {
            color = withAlpha(tint, DROP_ALPHA)
            style = Paint.Style.FILL
        }
        // An upright hairline on whole pixels, so it is the same picture on every renderer.
        val column = x.toInt().toFloat()
        canvas.drawRect(column, y, column + max(1f, density.toInt().toFloat()), geometry.height, drop)
        val radius = MARK_RADIUS_DP * density
        canvas.drawCircle(x, y, radius + MARK_RING_DP * density, fillPaint(Color.WHITE))
        canvas.drawCircle(x, y, radius, fillPaint(tint))
    }

    private fun panelShape(width: Float, height: Float, innerCornerRadius: Float): Path = Path().apply {
        val radius = innerCornerRadius.coerceIn(0f, minOf(width, height) / 2f)
        val radii = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, radius, radius)
        addRoundRect(RectF(0f, 0f, width, height), radii, Path.Direction.CW)
    }

    private fun fillPaint(@ColorInt color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    @ColorInt
    private fun opaque(@ColorInt color: Int): Int = color or OPAQUE_MASK

    @ColorInt
    private fun withAlpha(@ColorInt color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** Where the profile's heights and the hiker's mark are drawn in a [width] by [height] bitmap. */
    private class ProfileGeometry(val profile: TrailStatsProfile, val width: Float, val height: Float, density: Float) {
        private val top = TOP_INSET_DP * density
        private val rise = max(0f, height - top - FLOOR_INSET_DP * density)
        private val lastIndex = max(1, profile.levels.lastIndex)

        fun x(index: Int): Float = xAt(index.toDouble() / lastIndex)

        fun y(index: Int): Float = top + (1f - profile.levels[index].toFloat()) * rise

        fun xAt(fraction: Double): Float = fraction.coerceIn(0.0, 1.0).toFloat() * width

        fun yAt(fraction: Double): Float = top + (1f - profile.levelAt(fraction).toFloat()) * rise
    }

    private const val MIN_BITMAP_PX = 2
    private const val OPAQUE_MASK = -0x1000000
    private const val RGB_MASK = 0x00FFFFFF

    /**
     * Alphas out of 255: the fill under the line, the hairline under the mark (a quarter and a half
     * of the hike's color), and the bar's track (the secondary text color at 28 percent).
     */
    private const val FILL_ALPHA = 61
    private const val DROP_ALPHA = 128
    private const val TRACK_ALPHA = 71

    /** Room above the highest point for the hiker's mark. */
    private const val TOP_INSET_DP = 7f

    /** The least fill under the lowest point, so it is not a bare edge. */
    private const val FLOOR_INSET_DP = 4f
    private const val LINE_WIDTH_DP = 2f
    private const val MARK_RADIUS_DP = 4.5f
    private const val MARK_RING_DP = 2f
}

/**
 * [source], unpremultiplied, laid over the opaque [ground], each channel rounded to the nearest
 * step: whole numbers only, so it comes out the same on every machine.
 */
@ColorInt
private fun blendOver(@ColorInt source: Int, @ColorInt ground: Int): Int {
    val alpha = Color.alpha(source)
    fun channel(top: Int, bottom: Int) =
        (top * alpha + bottom * (FULL_CHANNEL - alpha) + FULL_CHANNEL / 2) / FULL_CHANNEL
    return Color.argb(
        FULL_CHANNEL,
        channel(Color.red(source), Color.red(ground)),
        channel(Color.green(source), Color.green(ground)),
        channel(Color.blue(source), Color.blue(ground))
    )
}

private const val FULL_CHANNEL = 255
