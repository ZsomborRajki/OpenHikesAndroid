package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.ColorInt
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailStatsProfile
import kotlin.math.max

/**
 * Draws the two pictures of the Trail Stats widget: the narrow map panel and the route's elevation
 * profile. A widget is `RemoteViews`, which has no canvas of its own, so both are bitmaps, drawn off
 * the main thread in the Glance session like [TrailWidgetBitmapRenderer]'s.
 *
 * **Both are opaque.** Each fills itself with the widget's own background before drawing, and its
 * shaded parts are colors blended here rather than see-through paint, so what the launcher shows is
 * exactly what was drawn, on any wallpaper and in any theme.
 */
internal object TrailStatsBitmapRenderer {
    /**
     * The map panel: a tonal fill holding the trail's line, its paused stretches and the hiker's
     * fix, fitted to the panel. [innerCornerRadiusPx] rounds the one corner that faces the figures,
     * the bottom-start corner of the large size's panel; the widget's own rounding clips the rest.
     */
    @Suppress("LongParameterList")
    fun renderPanel(
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int>,
        liveFix: GeoCoordinate?,
        @ColorInt tintColorArgb: Int,
        @ColorInt groundArgb: Int,
        @ColorInt panelArgb: Int,
        widthPx: Int,
        heightPx: Int,
        innerCornerRadiusPx: Float,
        lineWidthPx: Float,
        insetPx: Float,
        isDarkTheme: Boolean
    ): Bitmap {
        val width = widthPx.coerceAtLeast(MIN_BITMAP_PX)
        val height = heightPx.coerceAtLeast(MIN_BITMAP_PX)
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(opaque(groundArgb))
        val shape = panelShape(width.toFloat(), height.toFloat(), innerCornerRadiusPx)
        canvas.drawPath(shape, fillPaint(opaque(panelArgb)))
        canvas.withClip(shape) {
            TrailWidgetBitmapRenderer.drawTrail(
                canvas = this,
                polyline = polyline,
                pauseIndices = pauseIndices,
                liveFix = liveFix,
                tintColorArgb = tintColorArgb,
                lineWidthPx = lineWidthPx,
                widthPx = width,
                heightPx = height,
                insetPx = insetPx,
                isDarkTheme = isDarkTheme
            )
        }
        return bitmap
    }

    /**
     * The route's elevation profile: each walked piece of the route a line of its own with a fill
     * under it, and the hiker's mark where the profile has a position. A pause or a lift between two
     * pieces is a gap, never a slope, as the route's climb counts none there.
     */
    @Suppress("LongParameterList")
    fun renderProfile(
        profile: TrailStatsProfile,
        @ColorInt tintColorArgb: Int,
        @ColorInt groundArgb: Int,
        widthPx: Int,
        heightPx: Int,
        density: Float
    ): Bitmap {
        val width = widthPx.coerceAtLeast(MIN_BITMAP_PX)
        val height = heightPx.coerceAtLeast(MIN_BITMAP_PX)
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val ground = opaque(groundArgb)
        val tint = opaque(tintColorArgb)
        canvas.drawColor(ground)
        val geometry = ProfileGeometry(profile, width.toFloat(), height.toFloat(), density)
        val fill = fillPaint(blend(tint, ground, FILL_SHARE))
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
        profile.position?.let { position -> drawMark(canvas, geometry, position, tint, ground, density) }
        return bitmap
    }

    /**
     * The hiker: a dot on the line, ringed in white, with a hairline down to the foot of the
     * profile so the eye finds how far along they are.
     */
    @Suppress("LongParameterList")
    private fun drawMark(
        canvas: Canvas,
        geometry: ProfileGeometry,
        position: Double,
        @ColorInt tint: Int,
        @ColorInt ground: Int,
        density: Float
    ) {
        val x = geometry.xAt(position)
        val y = geometry.yAt(position)
        val drop = Paint().apply {
            color = blend(tint, ground, DROP_SHARE)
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

    /** [top] laid over [bottom] at [share], worked out in whole numbers into an opaque color. */
    @ColorInt
    internal fun blend(@ColorInt top: Int, @ColorInt bottom: Int, share: Int): Int {
        fun mix(over: Int, under: Int): Int =
            (over * share + under * (SHARE_SCALE - share) + SHARE_SCALE / 2) / SHARE_SCALE
        return Color.rgb(
            mix(Color.red(top), Color.red(bottom)),
            mix(Color.green(top), Color.green(bottom)),
            mix(Color.blue(top), Color.blue(bottom))
        )
    }

    @ColorInt
    private fun opaque(@ColorInt color: Int): Int = color or OPAQUE_MASK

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

    /** Shares out of [SHARE_SCALE]: the fill under the line, and the hairline under the mark. */
    private const val SHARE_SCALE = 100
    private const val FILL_SHARE = 24
    private const val DROP_SHARE = 50

    /** Room above the highest point for the hiker's mark. */
    private const val TOP_INSET_DP = 7f

    /** The least fill under the lowest point, so it is not a bare edge. */
    private const val FLOOR_INSET_DP = 4f
    private const val LINE_WIDTH_DP = 2f
    private const val MARK_RADIUS_DP = 4.5f
    private const val MARK_RING_DP = 2f
}
