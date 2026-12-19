package app.openhikes.core.common.photos

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Shared encoded-byte budget for reading single photo originals from files or content streams
 * before any decoder or storage copy runs. Always enforces the cap on actual bytes read rather
 * than trusting [InputStream.available] or provider metadata, stopping as soon as one byte past
 * [maxBytes] is observed.
 */
object PhotoByteBudget {
    const val MAX_PHOTO_BYTES: Int = 64 * 1024 * 1024
    private const val STREAM_BUFFER_SIZE: Int = 8192
    private const val FILE_CHUNK_SIZE: Int = 64 * 1024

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
     * Reads [stream] under [maxBytes] from a coroutine, closing [stream] as soon as the caller is
     * cancelled so a provider read blocked waiting for more data is released instead of holding
     * the descriptor and buffer until the provider answers. Cancellation is rethrown, never
     * reported as an unreadable photo.
     */
    suspend fun readBoundedStreamCancellable(stream: InputStream, maxBytes: Int = MAX_PHOTO_BYTES): ByteArray? {
        val activeContext = currentCoroutineContext()
        return closeOnCancellation(stream) {
            try {
                readBoundedStream(stream = stream, maxBytes = maxBytes, checkActive = { activeContext.ensureActive() })
            } catch (failure: IOException) {
                activeContext.ensureActive()
                throw failure
            }
        }
    }

    /**
     * Runs the blocking [block] and closes [resource] from the cancelling thread if the caller is
     * cancelled first, which makes a read blocked on [resource] fail instead of waiting. The
     * caller still owns closing [resource] after a normal completion.
     */
    // Unconfined runs the close on the cancelling thread while the reading thread stays blocked.
    @Suppress("InjectDispatcher")
    suspend fun <T> closeOnCancellation(resource: Closeable, block: () -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val closer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) {
                    runCatching { resource.close() }
                }
            }
        }
        try {
            block()
        } finally {
            finished.set(true)
            closer.cancel()
        }
    }

    /**
     * Reads [file] under [maxBytes] with a single allocation sized from the file's length, still
     * enforcing [maxBytes] on the bytes actually read: a file shorter than its length returns what
     * was read, and one that grew is read on only within the remaining budget.
     */
    fun readBoundedFile(file: File, maxBytes: Int = MAX_PHOTO_BYTES, checkActive: () -> Unit = {}): ByteArray? {
        if (maxBytes <= 0 || !file.isFile) return null
        val expected = file.length()
        return when {
            expected > maxBytes.toLong() -> null
            expected <= 0L -> file.inputStream().use { stream ->
                readBoundedStream(stream = stream, maxBytes = maxBytes, checkActive = checkActive)
            }
            else -> file.inputStream().use { stream ->
                readSizedStream(stream, expected.toInt(), maxBytes, checkActive)
            }
        }
    }

    internal fun readSizedStream(
        stream: InputStream,
        expected: Int,
        maxBytes: Int,
        checkActive: () -> Unit = {}
    ): ByteArray? {
        val bytes = ByteArray(expected)
        var total = 0
        var ended = false
        while (total < expected && !ended) {
            checkActive()
            val read = stream.read(bytes, total, minOf(FILE_CHUNK_SIZE, expected - total))
            if (read <= 0) ended = true else total += read
        }
        checkActive()
        return if (ended) bytes.copyOf(total) else appendRemainder(stream, bytes, maxBytes, checkActive)
    }

    private fun appendRemainder(
        stream: InputStream,
        bytes: ByteArray,
        maxBytes: Int,
        checkActive: () -> Unit
    ): ByteArray? {
        val rest = if (bytes.size >= maxBytes) {
            if (stream.read() == -1) ByteArray(0) else null
        } else {
            readBoundedStream(stream = stream, maxBytes = maxBytes - bytes.size, checkActive = checkActive)
        }
        return when {
            rest == null -> null
            rest.isEmpty() -> bytes
            else -> bytes + rest
        }
    }
}
