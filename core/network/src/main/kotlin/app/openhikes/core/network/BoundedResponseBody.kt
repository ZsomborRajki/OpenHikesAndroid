package app.openhikes.core.network

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody

/**
 * The whole body, or `null` when it is longer than [maxBytes]; at most a little over `maxBytes` are
 * held. Counted as read, so an answer OkHttp unpacks by itself is measured unpacked.
 */
fun ResponseBody.boundedBytes(maxBytes: Long): ByteArray? {
    if (contentLength() > maxBytes) return null
    val source = source()
    return if (source.request(maxBytes + 1)) null else source.buffer.readByteArray()
}

/**
 * [boundedBytes] of an answer to this client, whose HTTP cache must not keep one that is too long:
 * it would be given again from there for as long as its headers allow.
 */
fun OkHttpClient.boundedBytes(response: Response, maxBytes: Long): ByteArray? {
    response.body.boundedBytes(maxBytes)?.let { return it }
    // Closing reads on for a moment, and may complete the copy the cache is making.
    response.close()
    forgetCached(response.request.url)
    return null
}

private fun OkHttpClient.forgetCached(url: HttpUrl) {
    try {
        val cached = cache?.urls() ?: return
        while (cached.hasNext()) {
            if (cached.next() == url.toString()) cached.remove()
        }
    } catch (_: IOException) {
        // The cache could not be read, so it answers nothing either.
    }
}
