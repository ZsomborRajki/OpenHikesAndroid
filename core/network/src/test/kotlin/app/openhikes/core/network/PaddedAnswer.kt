package app.openhikes.core.network

import mockwebserver3.MockResponse
import okio.Buffer
import okio.GzipSink
import okio.buffer

/**
 * An answer of [content] and then spaces, [unpackedLength] bytes long once OkHttp has unpacked it and
 * a few KB on its way: a limit has to count what an answer unpacks to.
 */
internal fun paddedAnswer(content: ByteArray, unpackedLength: Long): MockResponse.Builder {
    val packed = Buffer()
    GzipSink(packed).buffer().use { sink ->
        sink.write(content)
        var left = unpackedLength - content.size
        require(left >= 0) { "The content alone is longer than $unpackedLength bytes" }
        while (left > 0) {
            val count = minOf(left, SPACES.size.toLong()).toInt()
            sink.write(SPACES, 0, count)
            left -= count
        }
    }
    return MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(packed)
}

internal fun paddedAnswer(content: String, unpackedLength: Long): MockResponse.Builder =
    paddedAnswer(content.encodeToByteArray(), unpackedLength)

private val SPACES = ByteArray(8 * 1024) { ' '.code.toByte() }
