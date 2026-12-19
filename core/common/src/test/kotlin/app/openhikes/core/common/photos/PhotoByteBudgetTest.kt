package app.openhikes.core.common.photos

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoByteBudgetTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun readBoundedStreamAcceptsExactLimitAndStopsEarlyAtLimitPlusOne() {
        val exactBytes = ByteArray(128) { index -> (index % 251).toByte() }
        val exactStream = CountingInputStream(exactBytes, reportedAvailable = 0)
        assertThat(PhotoByteBudget.readBoundedStream(exactStream, maxBytes = 128)).isEqualTo(exactBytes)
        assertThat(exactStream.bytesDelivered).isEqualTo(128)

        val hugeBytes = ByteArray(64 * 1024) { 0x5A }
        val oversizedStream = CountingInputStream(hugeBytes, reportedAvailable = 0)
        assertThat(PhotoByteBudget.readBoundedStream(oversizedStream, maxBytes = 128)).isNull()
        assertThat(oversizedStream.bytesDelivered).isEqualTo(129)
    }

    @Test
    fun readBoundedStreamIgnoresMissingOrFalseAvailableLength() {
        val smallValid = ByteArray(64) { 0x2A }
        val falseHugeStream = CountingInputStream(smallValid, reportedAvailable = Int.MAX_VALUE)
        assertThat(PhotoByteBudget.readBoundedStream(falseHugeStream, maxBytes = 64)).isEqualTo(smallValid)

        val oversized = ByteArray(65) { 0x7F }
        val falseSmallStream = CountingInputStream(oversized, reportedAvailable = 16)
        assertThat(PhotoByteBudget.readBoundedStream(falseSmallStream, maxBytes = 64)).isNull()
        assertThat(falseSmallStream.bytesDelivered).isEqualTo(65)
    }

    @Test
    fun readBoundedStreamPropagatesIoInterruptionAndCancellation() {
        val interrupted = object : InputStream() {
            private var emitted = 0
            override fun read(): Int {
                if (emitted >= 10) throw IOException("Interrupted mid-stream")
                emitted += 1
                return 0x42
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (emitted >= 10) throw IOException("Interrupted mid-stream")
                val count = minOf(len, 10 - emitted)
                b.fill(0x42, off, off + count)
                emitted += count
                return count
            }
        }
        val ioFailure = runCatching {
            PhotoByteBudget.readBoundedStream(interrupted, maxBytes = 128)
        }.exceptionOrNull()
        assertThat(ioFailure).isInstanceOf(IOException::class.java)

        val tracking = CountingInputStream(ByteArray(1024) { 0x11 }, chunkLimit = 16)
        var checks = 0
        val cancellation = runCatching {
            PhotoByteBudget.readBoundedStream(tracking, maxBytes = 1024) {
                checks += 1
                if (checks == 3) throw CancellationException("Cancelled mid-read")
            }
        }.exceptionOrNull()
        assertThat(cancellation).isInstanceOf(CancellationException::class.java)
        assertThat(tracking.bytesDelivered).isEqualTo(32)
    }

    @Test
    fun readBoundedFileEnforcesExactLimitAndRejectsOversizedOrInvalidLimits() {
        val exact = tempFolder.newFile("exact.jpg").apply { writeBytes(ByteArray(64) { 0x1A }) }
        val oversized = tempFolder.newFile("oversized.jpg").apply { writeBytes(ByteArray(65) { 0x1B }) }
        val missing = tempFolder.root.resolve("missing.jpg")

        assertThat(PhotoByteBudget.readBoundedFile(exact, maxBytes = 64)).hasLength(64)
        assertThat(PhotoByteBudget.readBoundedFile(oversized, maxBytes = 64)).isNull()
        assertThat(PhotoByteBudget.readBoundedFile(missing, maxBytes = 64)).isNull()
        assertThat(PhotoByteBudget.readBoundedFile(exact, maxBytes = 0)).isNull()
    }

    @Test
    fun readSizedStreamTrustsActualBytesOverTheLength() {
        val short = CountingInputStream(ByteArray(40) { 0x01 })
        assertThat(PhotoByteBudget.readSizedStream(short, expected = 64, maxBytes = 64)).hasLength(40)

        val grewWithinBudget = CountingInputStream(ByteArray(60) { 0x02 })
        assertThat(PhotoByteBudget.readSizedStream(grewWithinBudget, expected = 32, maxBytes = 64)).hasLength(60)

        val grewPastBudget = CountingInputStream(ByteArray(64 * 1024) { 0x03 })
        assertThat(PhotoByteBudget.readSizedStream(grewPastBudget, expected = 32, maxBytes = 64)).isNull()
        assertThat(grewPastBudget.bytesDelivered).isEqualTo(65)

        val exactWithExtraByte = CountingInputStream(ByteArray(65) { 0x04 })
        assertThat(PhotoByteBudget.readSizedStream(exactWithExtraByte, expected = 64, maxBytes = 64)).isNull()
        assertThat(exactWithExtraByte.bytesDelivered).isEqualTo(65)
    }

    @Test
    fun readBoundedStreamCancellableClosesAStreamBlockedMidRead() = runBlocking {
        val stalled = StalledInputStream(deliverBeforeStall = 64)
        val reader = Executors.newSingleThreadExecutor()
        try {
            val job = launch(reader.asCoroutineDispatcher()) {
                PhotoByteBudget.readBoundedStreamCancellable(stalled, maxBytes = 64)
            }
            assertThat(stalled.stalled.await(5, TimeUnit.SECONDS)).isTrue()

            job.cancel()
            withTimeout(5_000) { job.join() }

            assertThat(job.isCancelled).isTrue()
            assertThat(stalled.closed.count).isEqualTo(0)
            assertThat(stalled.bytesDelivered).isEqualTo(64)
        } finally {
            reader.shutdownNow()
        }
    }

    /** Delivers [deliverBeforeStall] bytes, then blocks the next read until [close] is called. */
    private class StalledInputStream(private val deliverBeforeStall: Int) : InputStream() {
        val stalled = CountDownLatch(1)
        val closed = CountDownLatch(1)

        @Volatile
        var bytesDelivered: Int = 0
            private set

        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (bytesDelivered < deliverBeforeStall) {
                val count = minOf(len, deliverBeforeStall - bytesDelivered)
                b.fill(0x33, off, off + count)
                bytesDelivered += count
                return count
            }
            stalled.countDown()
            if (!closed.await(STALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)) error("Stream was never closed")
            throw IOException("Stream closed")
        }

        override fun close() {
            closed.countDown()
        }

        private companion object {
            const val STALL_TIMEOUT_SECONDS = 10L
        }
    }

    private class CountingInputStream(
        data: ByteArray,
        private val reportedAvailable: Int = 0,
        private val chunkLimit: Int = Int.MAX_VALUE
    ) : InputStream() {
        private val delegate = ByteArrayInputStream(data)
        var bytesDelivered: Int = 0
            private set

        override fun available(): Int = reportedAvailable

        override fun read(): Int {
            val next = delegate.read()
            if (next != -1) bytesDelivered += 1
            return next
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = delegate.read(b, off, minOf(len, chunkLimit))
            if (count > 0) bytesDelivered += count
            return count
        }
    }
}
