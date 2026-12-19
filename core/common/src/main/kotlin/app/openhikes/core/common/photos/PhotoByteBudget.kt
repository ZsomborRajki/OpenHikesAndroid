package app.openhikes.core.common.photos

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Shared encoded-byte budget for reading single photo originals from files or content streams
 * before any decoder or storage copy runs. Always enforces the cap on actual bytes read rather
 * than trusting [InputStream.available] or provider metadata, stopping as soon as one byte past
 * [maxBytes] is observed.
 */
object PhotoByteBudget {
    const val MAX_PHOTO_BYTES: Int = 64 * 1024 * 1024
    private const val STREAM_BUFFER_SIZE: Int = 8192

    /**
     * Reads at most [maxBytes] bytes from [stream], returning `null` if [maxBytes] is not positive
     * or if [stream] yields at least one byte beyond [maxBytes]. Calls [checkActive] before each
     * read so cooperative coroutine cancellation aborts promptly.
     */
    fun readBoundedStream(
        stream: InputStream,
        maxBytes: Int = MAX_PHOTO_BYTES,
        checkActive: () -> Unit = {}
    ): ByteArray? {
        if (maxBytes <= 0) return null
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(minOf(STREAM_BUFFER_SIZE, maxBytes))
        var total = 0
        while (total < maxBytes) {
            checkActive()
            val read = stream.read(buffer, 0, minOf(buffer.size, maxBytes - total))
            if (read <= 0) break
            output.write(buffer, 0, read)
            total += read
        }
        checkActive()
        val exceeded = total == maxBytes && stream.read() != -1
        return if (exceeded) null else output.toByteArray()
    }

    /**
     * Reads [file] under [maxBytes], rejecting oversized files before allocating a full-file
     * buffer while still enforcing [maxBytes] on the actual stream bytes read.
     */
    fun readBoundedFile(file: File, maxBytes: Int = MAX_PHOTO_BYTES, checkActive: () -> Unit = {}): ByteArray? {
        if (maxBytes <= 0 || !file.isFile || file.length() > maxBytes.toLong()) return null
        return file.inputStream().use { stream ->
            readBoundedStream(stream = stream, maxBytes = maxBytes, checkActive = checkActive)
        }
    }
}
