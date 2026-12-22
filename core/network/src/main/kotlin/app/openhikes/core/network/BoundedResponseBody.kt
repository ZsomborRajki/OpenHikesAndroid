package app.openhikes.core.network

import okhttp3.ResponseBody

/** The whole body, or `null` when it is longer than [maxBytes]; at most `maxBytes + 1` bytes are read. */
internal fun ResponseBody.boundedBytes(maxBytes: Long): ByteArray? {
    if (contentLength() > maxBytes) return null
    val source = source()
    return if (source.request(maxBytes + 1)) null else source.buffer.readByteArray()
}
