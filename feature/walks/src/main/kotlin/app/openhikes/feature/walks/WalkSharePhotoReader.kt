package app.openhikes.feature.walks

import android.content.Context
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Seam reading raw image bytes from a system Photo Picker URI off the main thread so library
 * photo loads are owned by the navigation-scoped [WalkShareViewModel] and survive rotation.
 */
fun interface WalkSharePhotoReader {
    suspend fun readBytes(uriString: String): ByteArray?
}

internal class ContentResolverWalkSharePhotoReader @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WalkSharePhotoReader {
    override suspend fun readBytes(uriString: String): ByteArray? = withContext(ioDispatcher) {
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return@withContext null
        try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }?.takeIf { it.isNotEmpty() }
    }
}
