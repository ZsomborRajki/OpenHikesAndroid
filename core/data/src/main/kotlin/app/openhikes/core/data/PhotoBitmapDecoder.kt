package app.openhikes.core.data

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/**
 * Decodes upright software bitmaps for viewers, thumbnails, and sharing. Call off the main thread.
 */
object PhotoBitmapDecoder {
    /**
     * Whether Android has a decoder for [bytes] that accepts their header, which is as much as an
     * import asks of an untrusted file. No pixels are decoded, so it costs neither the memory nor the
     * time of a large photo and never refuses one for its size; a file cut short or damaged past its
     * header passes, and shows up as unreadable only where it is drawn.
     */
    fun canOpen(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { _, _, _ -> throw HeaderAccepted() }
            true
        } catch (_: HeaderAccepted) {
            true
        } catch (_: IOException) {
            false
        }
    }

    fun decodeUprightBitmap(bytes: ByteArray, maxEdgePx: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        return decodeUprightBitmap(ImageDecoder.createSource(bytes), maxEdgePx)
    }

    fun decodeUprightBitmap(source: ImageDecoder.Source, maxEdgePx: Int): Bitmap? {
        if (maxEdgePx <= 0) return null
        return try {
            // A resolver source opens its provider here, when Android starts decoding.
            askProvider {
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    // The header size already accounts for EXIF, as does the decoded bitmap.
                    val width = info.size.width
                    val height = info.size.height
                    val longest = maxOf(width, height)
                    if (longest > maxEdgePx) {
                        val scale = maxEdgePx.toDouble() / longest
                        decoder.setTargetSize(
                            (width * scale).roundToInt().coerceAtLeast(1),
                            (height * scale).roundToInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }
        } catch (failure: IOException) {
            // A DecodeException can carry the exception thrown while reading the source.
            (failure.cause as? CancellationException)?.let { throw it }
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Stops [canOpen]'s decode where the pixels would start. */
    private class HeaderAccepted : RuntimeException()
}
