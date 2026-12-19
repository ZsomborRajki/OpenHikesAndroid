package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Seam decoding a display-sized bitmap from a system Photo Picker URI off the main thread so
 * library photo loads are owned by the navigation-scoped [WalkShareViewModel], survive rotation,
 * and avoid buffering the full encoded original in memory before decoding.
 */
fun interface WalkSharePhotoReader {
    suspend fun readBitmap(uriString: String, maxEdgePx: Int): Bitmap?
}

internal class ContentResolverWalkSharePhotoReader @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WalkSharePhotoReader {
    override suspend fun readBitmap(uriString: String, maxEdgePx: Int): Bitmap? = withContext(ioDispatcher) {
        if (maxEdgePx <= 0) return@withContext null
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return@withContext null
        currentCoroutineContext().ensureActive()
        try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val longest = max(info.size.width, info.size.height)
                if (longest > maxEdgePx && longest > 0) {
                    val ratio = maxEdgePx.toFloat() / longest.toFloat()
                    val targetW = (info.size.width * ratio).roundToInt().coerceAtLeast(1)
                    val targetH = (info.size.height * ratio).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(targetW, targetH)
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (!currentCoroutineContext().isActive) {
                bitmap.recycle()
                currentCoroutineContext().ensureActive()
            }
            bitmap
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }
}
