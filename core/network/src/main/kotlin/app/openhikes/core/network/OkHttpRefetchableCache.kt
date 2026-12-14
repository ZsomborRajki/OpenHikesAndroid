package app.openhikes.core.network

import app.openhikes.core.common.storage.RefetchableCache
import java.io.IOException
import okhttp3.Cache

/**
 * A [RefetchableCache] over an OkHttp response cache, measured and emptied through the [Cache]
 * that owns it rather than by deleting its directory under the client still writing to it.
 */
internal class OkHttpRefetchableCache(private val cache: Cache) : RefetchableCache {
    override suspend fun byteCount(): Long = try {
        cache.size().coerceAtLeast(0L)
    } catch (_: IOException) {
        0L
    }

    override suspend fun clear() {
        cache.evictAll()
    }
}
