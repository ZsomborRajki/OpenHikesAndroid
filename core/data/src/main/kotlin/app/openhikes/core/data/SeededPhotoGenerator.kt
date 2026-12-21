package app.openhikes.core.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream

/**
 * Deterministic generator of minimal valid JPEG images for seeded photo fixtures.
 */
object SeededPhotoGenerator {
    private const val WIDTH_PX = 320
    private const val HEIGHT_PX = 240
    private const val JPEG_QUALITY = 85
    private const val RED_BASE = 54
    private const val RED_STEP = 37
    private const val GREEN_BASE = 112
    private const val GREEN_STEP = 29
    private const val BLUE_BASE = 84
    private const val BLUE_STEP = 43
    private const val COLOR_MOD = 180
    private const val ACCENT_RADIUS = 56f

    fun generateJpeg(seed: Int): ByteArray {
        val bitmap = createBitmap(WIDTH_PX, HEIGHT_PX)
        val canvas = Canvas(bitmap)
        val red = (RED_BASE + seed * RED_STEP) % COLOR_MOD
        val green = (GREEN_BASE + seed * GREEN_STEP) % COLOR_MOD
        val blue = (BLUE_BASE + seed * BLUE_STEP) % COLOR_MOD
        canvas.drawColor(Color.rgb(red, green, blue))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(
                (red + COLOR_MOD / 2).coerceAtMost(255),
                (green + COLOR_MOD / 2).coerceAtMost(255),
                (blue + COLOR_MOD / 2).coerceAtMost(255)
            )
        }
        canvas.drawCircle(WIDTH_PX / 2f, HEIGHT_PX / 2f, ACCENT_RADIUS, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
