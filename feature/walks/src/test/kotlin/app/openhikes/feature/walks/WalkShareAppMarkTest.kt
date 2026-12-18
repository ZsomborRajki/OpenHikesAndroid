package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareAppMarkTest {
    private fun drawn(mark: Drawable, side: Int): Bitmap {
        val bitmap = createBitmap(side, side)
        mark.setBounds(0, 0, side, side)
        mark.draw(Canvas(bitmap))
        return bitmap
    }

    @Test
    fun onlyTheMiddleOfEachLayerIsShown() {
        val mark = WalkShareAppMark(ColorDrawable(Color.BLUE), FramedLayer())
        val bitmap = drawn(mark, side = 72)

        // The frame is the sixth of a layer that overhangs a launcher's mask: none of it shows.
        val colors = (0 until 72).flatMap { y -> (0 until 72).map { x -> bitmap.getPixel(x, y) } }
        assertThat(colors.count { Color.red(it) > 0 }).isEqualTo(0)
        // The layer's own middle is the mark's.
        assertThat(bitmap.getPixel(36, 36)).isEqualTo(Color.GREEN)
        assertThat(bitmap.getPixel(36, 4)).isEqualTo(Color.BLUE)
        bitmap.recycle()
    }

    @Test
    fun theMarkIsCutToARoundedSquare() {
        val mark = WalkShareAppMark(ColorDrawable(Color.BLUE), ColorDrawable(Color.TRANSPARENT))
        val bitmap = drawn(mark, side = 72)

        for ((x, y) in listOf(0 to 0, 71 to 0, 0 to 71, 71 to 71)) {
            assertThat(Color.alpha(bitmap.getPixel(x, y))).isEqualTo(0)
        }
        assertThat(bitmap.getPixel(36, 0)).isEqualTo(Color.BLUE)
        assertThat(bitmap.getPixel(0, 36)).isEqualTo(Color.BLUE)
        bitmap.recycle()
    }

    @Test
    fun aLayerManyTimesTheMarksSizeIsAveragedDownRatherThanSteppedOver() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // A white line one pixel wide in every eight, on black: an eighth of white, however small.
        val lines = createBitmap(LAYER_SIDE, LAYER_SIDE).apply {
            density = context.resources.displayMetrics.densityDpi
            val canvas = Canvas(this)
            canvas.drawColor(Color.BLACK)
            val white = Paint().apply { color = Color.WHITE }
            for (x in 0 until LAYER_SIDE step LINE_SPACING) {
                canvas.drawRect(x.toFloat(), 0f, x + 1f, LAYER_SIDE.toFloat(), white)
            }
        }
        val mark = WalkShareAppMark(ColorDrawable(Color.BLACK), BitmapDrawable(context.resources, lines))
        val side = LAYER_SIDE * 2 / 3 / LINE_SPACING
        val bitmap = drawn(mark, side)

        // One reduction of eight to one reads between the lines and draws none of them.
        val levels = (side / 4 until side * 3 / 4).map { x -> Color.red(bitmap.getPixel(x, side / 2)) }
        val eighth = 255 / LINE_SPACING
        for (level in levels) {
            assertThat(level).isIn(eighth - 3..eighth + 3)
        }
        bitmap.recycle()
        lines.recycle()
    }

    /**
     * A layer that paints red over the sixth of its bounds along each edge and a green dot at its
     * center, and is clear between them.
     */
    private class FramedLayer : Drawable() {
        private val paint = Paint()

        override fun draw(canvas: Canvas) {
            val left = bounds.left.toFloat()
            val top = bounds.top.toFloat()
            val right = bounds.right.toFloat()
            val bottom = bounds.bottom.toFloat()
            val frame = bounds.width() / 6f
            paint.color = Color.RED
            canvas.drawRect(left, top, right, top + frame, paint)
            canvas.drawRect(left, bottom - frame, right, bottom, paint)
            canvas.drawRect(left, top, left + frame, bottom, paint)
            canvas.drawRect(right - frame, top, right, bottom, paint)
            paint.color = Color.GREEN
            val centerX = bounds.exactCenterX()
            val centerY = bounds.exactCenterY()
            canvas.drawRect(centerX - DOT, centerY - DOT, centerX + DOT, centerY + DOT, paint)
        }

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private companion object {
        const val LAYER_SIDE = 432
        const val LINE_SPACING = 8
        const val DOT = 3f
    }
}
