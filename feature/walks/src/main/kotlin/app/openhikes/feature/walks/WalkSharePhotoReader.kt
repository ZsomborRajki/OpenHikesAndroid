package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.PhotoBitmapDecoder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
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
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = PhotoBitmapDecoder.decodeUprightBitmap(source, maxEdgePx) ?: return@withContext null
        if (!currentCoroutineContext().isActive) {
            bitmap.recycle()
            currentCoroutineContext().ensureActive()
        }
        bitmap
    }
}
