package app.openhikes.core.data

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

internal object PhotoBitmapEncoder {
    private const val MAX_STRIP_PIXELS = 4 * 1024 * 1024 // 16 MiB of ARGB_8888 pixels

    fun renderThumbnailJpeg(rawBytes: ByteArray, maxEdgePx: Int): ByteArray? =
        PhotoBitmapDecoder.decodeUprightBitmap(rawBytes, maxEdgePx)
            ?.encodeJpegAndRecycle(HikePhotoStore.THUMBNAIL_JPEG_QUALITY)

    fun renderPreviewJpeg(source: ImageDecoder.Source, maxEdgePx: Int, quality: Int): ByteArray? =
        PhotoBitmapDecoder.decodeUprightBitmap(source, maxEdgePx)?.encodeJpegAndRecycle(quality)

    /** Saves full-resolution upright camera pixels as a new JPEG without the source EXIF. */
    fun bakeOrientationToJpeg(rawBytes: ByteArray, quality: Int): ByteArray? {
        val exif = try {
            ExifInterface(ByteArrayInputStream(rawBytes))
        } catch (_: IOException) {
            null
        }
        val rotation = exif?.rotationDegrees ?: 0
        val flip = exif?.isFlipped == true
        val bitmap = if (rotation == 0 && !flip) {
            PhotoBitmapDecoder.decodeUprightBitmap(rawBytes, maxEdgePx = Int.MAX_VALUE)
        } else {
            decodeCameraInStrips(rawBytes, rotation, flip)
        }
        return bitmap?.encodeJpegAndRecycle(quality)
    }

    /**
     * ImageDecoder can allocate a second native pixel buffer to orient a full-size image.
     * Decode the raw JPEG in strips so only the upright destination is held at full resolution.
     */
    private fun decodeCameraInStrips(bytes: ByteArray, rotation: Int, flip: Boolean): Bitmap? {
        val decoder = try {
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        } catch (_: IOException) {
            null
        } ?: return null
        return try {
            val transform = Matrix().apply {
                // ExifInterface reports the rotation after a horizontal flip.
                if (flip) postScale(-1f, 1f)
                postRotate(rotation.toFloat())
            }
            val bounds = RectF(0f, 0f, decoder.width.toFloat(), decoder.height.toFloat())
            transform.mapRect(bounds)
            transform.postTranslate(-bounds.left, -bounds.top)
            drawCameraStrips(decoder, transform, bounds.width().roundToInt(), bounds.height().roundToInt())
        } finally {
            decoder.recycle()
        }
    }

    private fun drawCameraStrips(decoder: BitmapRegionDecoder, transform: Matrix, width: Int, height: Int): Bitmap? {
        val imageHeight = decoder.height
        val imageWidth = decoder.width
        val maxStripHeight = maxOf(1, imageHeight / 2)
        val stripHeight = (MAX_STRIP_PIXELS / imageWidth).coerceIn(1, maxStripHeight)
        val region = Rect(0, 0, imageWidth, stripHeight)
        val firstStrip = decoder.decodeRegion(region, null) ?: return null
        var upright: Bitmap? = null
        var complete = false
        try {
            upright = createBitmap(
                width,
                height,
                firstStrip.config ?: Bitmap.Config.ARGB_8888,
                firstStrip.hasAlpha(),
                firstStrip.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
            )
            val canvas = Canvas(upright).apply { concat(transform) }
            firstStrip.drawAndRecycle(canvas, top = 0)
            var top = stripHeight
            while (top < imageHeight) {
                val bottom = top + minOf(stripHeight, imageHeight - top)
                region.set(0, top, imageWidth, bottom)
                val strip = decoder.decodeRegion(region, null) ?: break
                strip.drawAndRecycle(canvas, top)
                top = bottom
            }
            complete = top == imageHeight
            return upright.takeIf { complete }
        } finally {
            if (!firstStrip.isRecycled) firstStrip.recycle()
            if (!complete) upright?.recycle()
        }
    }

    private fun Bitmap.drawAndRecycle(canvas: Canvas, top: Int) {
        try {
            canvas.drawBitmap(this, 0f, top.toFloat(), null)
        } finally {
            recycle()
        }
    }

    private fun Bitmap.encodeJpegAndRecycle(quality: Int): ByteArray? = try {
        val output = ByteArrayOutputStream()
        if (compress(Bitmap.CompressFormat.JPEG, quality, output)) output.toByteArray() else null
    } finally {
        recycle()
    }
}
