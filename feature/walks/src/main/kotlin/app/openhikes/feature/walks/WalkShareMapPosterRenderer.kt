package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareMapPoster
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import kotlin.math.roundToInt

/**
 * Draws the trail's map picture for a share card: the trail fitted where
 * [WalkShareMapPoster.trailFrame] leaves room for it, in white over the hike's own color darkening
 * downwards, at exactly the exported picture's size for [WalkShareFormat], so it is never scaled or
 * cut. Off the main thread: it is a bitmap the export's size.
 */
internal object WalkShareMapPosterRenderer {
    fun render(shape: WalkShareRouteShape, tintArgb: Int, format: WalkShareFormat): Bitmap {
        val width = WalkShareFormat.PIXEL_WIDTH
        val height = format.pixelHeight
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val gradient = LinearGradient(
            0f,
            0f,
            0f,
            height.toFloat(),
            shaded(tintArgb, WalkShareMapPoster.TOP_SHADE.toFloat()),
            shaded(tintArgb, WalkShareMapPoster.BOTTOM_SHADE.toFloat()),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply { shader = gradient })

        val size = WalkShareSize(width = width.toDouble(), height = height.toDouble())
        WalkShareTrailPainter.draw(
            canvas = canvas,
            trail = WalkShareMapPoster.placed(shape.trail, size),
            walked = WalkShareMapPoster.placed(shape.walked, size),
            colors = WalkShareTrailColors(
                lineArgb = Color.WHITE,
                casingArgb = withAlpha(Color.BLACK, WalkShareMapPoster.CASING_OPACITY.toFloat())
            ),
            stroke = WalkShareTrailStroke.Poster,
            metric = WalkShareLayout.unit(size).toFloat()
        )
        return bitmap
    }

    /** [colorArgb] mixed with black, [amount] of the way there, and opaque. */
    fun shaded(colorArgb: Int, amount: Float): Int {
        val kept = 1f - amount.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(colorArgb) * kept).roundToInt(),
            (Color.green(colorArgb) * kept).roundToInt(),
            (Color.blue(colorArgb) * kept).roundToInt()
        )
    }
}
