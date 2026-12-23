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
import app.openhikes.core.model.TrailStatsProfile
import kotlin.math.hypot
import kotlin.math.min

/**
 * Draws the Trail widget's ribbon: the shape of the route's climb as a low silhouette along the
 * widget's bottom edge.
 *
 * **It is the progress bar, with the trail's shape.** With nobody on the trail it is the whole climb
 * in one shade, which is what a placed widget shows most of the time. With a hiker on it, the ground
 * behind them is filled in the trail's color and they stand on the line as a dot. The fill is the
 * ground behind the hiker, by where they are and which way they are going, and never how much they
 * have covered: that share of a silhouette could be ground they never stood on. TalkBack still hears
 * the percentage. A route with no heights has no ribbon, and keeps the plain bar.
 *
 * **It runs out to the widget's sides**, while the route itself starts and ends where the widget's
 * content does, [sideInsetPx][renderGround] in, and the ground carries on level from its two ends.
 *
 * Two pictures, for the reason [TrailStatsBitmapRenderer] gives: the whole climb is a mask the
 * launcher tints with a theme color ([renderGround]), and what is behind the hiker is the trail's
 * own color on nothing, laid over it ([renderBehind]).
 */
internal object TrailRibbonRenderer {
    /** The whole climb, as a white mask. */
    fun renderGround(
        profile: TrailStatsProfile,
        widthPx: Int,
        heightPx: Int,
        sideInsetPx: Float,
        density: Float
    ): Bitmap {
        val geometry = Geometry(profile, widthPx, heightPx, sideInsetPx, density)
        val bitmap = createBitmap(geometry.widthPx, geometry.heightPx)
        draw(Canvas(bitmap), geometry, withAlpha(Color.WHITE, GROUND_ALPHA), withAlpha(Color.WHITE, EDGE_ALPHA))
        return bitmap
    }

    /**
     * The [behind] share of the climb in the trail's color, and the hiker's dot on the line at the
     * profile's position, on nothing.
     */
    @Suppress("LongParameterList")
    fun renderBehind(
        profile: TrailStatsProfile,
        behind: ClosedFloatingPointRange<Double>,
        @ColorInt tintColorArgb: Int,
        widthPx: Int,
        heightPx: Int,
        sideInsetPx: Float,
        density: Float
    ): Bitmap {
        val geometry = Geometry(profile, widthPx, heightPx, sideInsetPx, density)
        val bitmap = createBitmap(geometry.widthPx, geometry.heightPx)
        val canvas = Canvas(bitmap)
        val tint = tintColorArgb or Color.BLACK
        geometry.spanOf(behind)?.let { span ->
            canvas.withClip(span) {
                draw(this, geometry, withAlpha(tint, BEHIND_ALPHA), tint)
            }
        }
        profile.position?.let { position ->
            val radius = MARK_DIAMETER_DP * density / 2f
            val (x, y) = geometry.mark(position)
            canvas.drawCircle(x, y, geometry.markReach, fill(trailMarkGround(tint)))
            canvas.drawCircle(x, y, radius, fill(tint))
        }
        return bitmap
    }

    /**
     * Each walked piece of the route as ground with a line along its top. A lift or a pause between
     * two of them is a gap: the route counts no climb there.
     */
    private fun draw(canvas: Canvas, geometry: Geometry, @ColorInt ground: Int, @ColorInt edge: Int) {
        val floor = geometry.heightPx.toFloat()
        val fill = fill(ground)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = edge
            style = Paint.Style.STROKE
            strokeWidth = geometry.edgeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        for (run in geometry.runs()) {
            val line = Path().apply {
                moveTo(run.first().first, run.first().second)
                // A piece of one height is still drawn: the round cap makes a dot of it.
                if (run.size == 1) lineTo(run.first().first, run.first().second)
                for ((x, y) in run.drop(1)) lineTo(x, y)
            }
            val area = Path(line).apply {
                lineTo(run.last().first, floor)
                lineTo(run.first().first, floor)
                close()
            }
            canvas.drawPath(area, fill)
            canvas.drawPath(line, stroke)
        }
    }

    private fun fill(@ColorInt color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    @ColorInt
    private fun withAlpha(@ColorInt color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** Where the heights, the ground behind and the hiker's dot are drawn. */
    private class Geometry(
        private val profile: TrailStatsProfile,
        widthPx: Int,
        heightPx: Int,
        sideInsetPx: Float,
        density: Float
    ) {
        val widthPx = widthPx.coerceAtLeast(MIN_BITMAP_PX)
        val heightPx = heightPx.coerceAtLeast(MIN_BITMAP_PX)
        val edgeWidth = EDGE_WIDTH_DP * density
        val markReach = MARK_RING_DIAMETER_DP * density / 2f
        private val corner = WIDGET_CORNER_RADIUS_DP * density
        private val inset = sideInsetPx.coerceIn(0f, this.widthPx / 2f)
        private val routeWidth = this.widthPx - inset * 2f
        private val top = TOP_INSET_DP * density
        private val rise = (this.heightPx - top - FLOOR_INSET_DP * density).coerceAtLeast(0f)

        fun x(share: Double): Float = inset + share.coerceIn(0.0, 1.0).toFloat() * routeWidth

        /**
         * Where the hiker's dot stands: on the line, or as near it as the whole dot fits inside the
         * widget's edge and its rounded corners. A trail's start is often both its end of the ribbon
         * and its lowest ground, right in a corner.
         */
        fun mark(share: Double): Pair<Float, Float> {
            val x = x(share)
            val y = top + (1f - profile.levelAt(share).toFloat()) * rise
            val side = min(corner, widthPx / 2f)
            val centerX = x.coerceIn(side, widthPx - side)
            val centerY = min(y, heightPx - corner)
            val distance = hypot(x - centerX, y - centerY)
            val most = corner - markReach
            if (distance <= most) return x to y
            val pull = most / distance
            return centerX + (x - centerX) * pull to centerY + (y - centerY) * pull
        }

        /** The points along the top of each walked piece, level from the route's two ends to the sides. */
        fun runs(): List<List<Pair<Float, Float>>> {
            val last = profile.levels.lastIndex
            return profile.runs.map { run ->
                val points = run.map { index ->
                    x(index.toDouble() / last) to top + (1f - profile.levels[index].toFloat()) * rise
                }
                listOfNotNull((0f to points.first().second).takeIf { run.first == 0 }) +
                    points +
                    listOfNotNull((widthPx.toFloat() to points.last().second).takeIf { run.last == last })
            }
        }

        /**
         * The part of the ribbon a [share] of the route takes, or `null` for none of it. The level
         * ground past an end of the route goes with that end.
         */
        fun spanOf(share: ClosedFloatingPointRange<Double>): RectF? {
            if (share.start >= share.endInclusive) return null
            return RectF(
                if (share.start <= 0.0) 0f else x(share.start),
                0f,
                if (share.endInclusive >= 1.0) widthPx.toFloat() else x(share.endInclusive),
                heightPx.toFloat()
            )
        }
    }

    private const val MIN_BITMAP_PX = 2

    /** Alphas out of 255: 22 and 55 percent of the secondary text color, and 92 of the trail's. */
    private const val GROUND_ALPHA = 56
    private const val EDGE_ALPHA = 140
    private const val BEHIND_ALPHA = 235

    /** Room above the highest point for the hiker's dot. */
    private const val TOP_INSET_DP = 4f

    /** The least fill under the lowest point, so it is not a bare edge. */
    private const val FLOOR_INSET_DP = 3f
    private const val EDGE_WIDTH_DP = 1.25f
    private const val MARK_DIAMETER_DP = 5f
    private const val MARK_RING_DIAMETER_DP = 8f
}
