package app.openhikes.core.data

import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Real threads throughout: what is held here is that a blocked one is let go. */
@RunWith(RobolectricTestRunner::class)
class DocumentCallTest {
    /** Two threads: one stays blocked in the call while the other abandons it. */
    private val io = Executors.newFixedThreadPool(2).asCoroutineDispatcher()

    @After
    fun tearDown() = io.close()

    @Test
    fun givingUpOnAStreamThatNeverSendsAnythingClosesItAndEndsTheCall() = runBlocking {
        val stream = SilentStream()
        var answered = false
        val reading = launch {
            documentCall(calls = io, cleanup = io) { call -> call.reading(stream) { it.read() } }
            answered = true
        }
        assertThat(withContext(io) { stream.isRead.await(WAIT_SECONDS, TimeUnit.SECONDS) }).isTrue()

        reading.cancel()
        withTimeout(WAIT_SECONDS.seconds) { reading.join() }

        assertThat(stream.isClosed.count).isEqualTo(0)
        assertThat(answered).isFalse()
    }

    @Test
    fun aStreamHandedOverAfterGivingUpIsClosedUnread() {
        val caller = Job()
        val call = DocumentCall(caller)
        val stream = SilentStream()

        caller.cancel()
        call.abandon()

        assertThrows(CancellationException::class.java) { call.reading(stream) { it.read() } }
        assertThat(stream.isRead.count).isEqualTo(1)
        assertThat(stream.isClosed.count).isEqualTo(0)
    }

    @Test
    fun aProviderThatAnswersBeforeTheGivingUpIsActedOnStillHasItsStreamClosedUnread() = runBlocking {
        val stream = SilentStream()
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        // One thread, which the call holds: whatever giving up starts has to wait for it.
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { busy ->
            val reading = launch {
                documentCall(calls = busy, cleanup = busy) { call ->
                    asked.countDown()
                    check(answer.await(WAIT_SECONDS, TimeUnit.SECONDS)) { "The provider was never let go" }
                    call.reading(stream) { stream.isRead.countDown() }
                }
            }
            assertThat(withContext(io) { asked.await(WAIT_SECONDS, TimeUnit.SECONDS) }).isTrue()

            reading.cancel()
            answer.countDown()
            withTimeout(WAIT_SECONDS.seconds) { reading.join() }
        }

        assertThat(stream.isRead.count).isEqualTo(1)
        assertThat(stream.isClosed.count).isEqualTo(0)
    }

    @Test
    fun aCallThatAnswersHandsItsAnswerOrItsErrorOn() = runBlocking {
        assertThat(documentCall(calls = io, cleanup = io) { "answer" }).isEqualTo("answer")
        val failure = runCatching {
            documentCall<Int>(calls = io, cleanup = io) { throw IOException("gone") }
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    /** A pipe whose other end never writes: as on Android, only closing it ends a read. */
    private class SilentStream : InputStream() {
        val isRead = CountDownLatch(1)
        val isClosed = CountDownLatch(1)

        override fun read(): Int {
            isRead.countDown()
            check(isClosed.await(WAIT_SECONDS, TimeUnit.SECONDS)) { "Nothing closed the stream" }
            throw IOException("closed")
        }

        override fun close() = isClosed.countDown()
    }

    private companion object {
        const val WAIT_SECONDS = 20L
    }
}
