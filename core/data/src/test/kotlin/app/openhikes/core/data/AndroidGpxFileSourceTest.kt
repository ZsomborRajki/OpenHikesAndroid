package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.android.FakeDocumentProvider
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Reads through the real `ContentResolver`, on real threads: a provider blocks the one that asks. */
@RunWith(RobolectricTestRunner::class)
class AndroidGpxFileSourceTest {
    /** Two threads: one stays blocked in the provider while the other asks it to stop. */
    private val io = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
    private val source = AndroidGpxFileSource(ApplicationProvider.getApplicationContext<Context>(), io)
    private val provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FILE.authority)

    @After
    fun tearDown() = io.close()

    @Test
    fun readsAndStreamsWhatTheProviderHolds() = runBlocking {
        provider.serve(FILE) { "<gpx/>".encodeToByteArray() }

        assertThat(source.read(FILE.toString()))
            .isEqualTo(GpxFilePayload("Trail.gpx", "<gpx/>".encodeToByteArray()))
        assertThat(source.stream(FILE.toString()) { it.readBytes().decodeToString() }).isEqualTo("<gpx/>")
        assertThat(source.read(MISSING.toString())).isNull()
        assertThat(source.stream(MISSING.toString()) { it.read() }).isNull()
    }

    @Test
    fun givingUpAsksTheProviderToStopAndDropsWhatItAnswersAnyway() = runBlocking {
        val asked = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val answer = CountDownLatch(1)
        // Told to stop, it goes on until it has the file, as a provider may.
        provider.serve(FILE) { signal: CancellationSignal? ->
            checkNotNull(signal).setOnCancelListener(cancelled::countDown)
            asked.countDown()
            check(answer.await(WAIT_SECONDS, TimeUnit.SECONDS)) { "The file was never let go" }
            "<gpx/>".encodeToByteArray()
        }
        var consumed = false
        val reading = launch { source.stream(FILE.toString()) { consumed = true } }
        assertThat(withContext(io) { asked.await(WAIT_SECONDS, TimeUnit.SECONDS) }).isTrue()

        reading.cancel()
        assertThat(cancelled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
        answer.countDown()
        withTimeout(WAIT_SECONDS.seconds) { reading.join() }

        assertThat(consumed).isFalse()
    }

    @Test
    fun providersThatNeverAnswerLeaveTheAppItsOwnThreads() = runBlocking {
        val asked = CountDownLatch(APP_IO_THREADS)
        val cancelled = CountDownLatch(APP_IO_THREADS)
        val testIsOver = CountDownLatch(1)
        provider.serve(FILE) { signal: CancellationSignal? ->
            checkNotNull(signal).setOnCancelListener(cancelled::countDown)
            asked.countDown()
            testIsOver.await()
            ByteArray(0)
        }
        // This exercises the elasticity of Dispatchers.IO.limitedParallelism beyond the IO pool.
        // A test dispatcher or a fixed thread pool cannot model it.
        @Suppress("InjectDispatcher")
        val appIo = Dispatchers.IO
        val appSource = AndroidGpxFileSource(ApplicationProvider.getApplicationContext<Context>(), appIo)
        val stuck = List(APP_IO_THREADS) { launch { appSource.stream(FILE.toString()) { it.read() } } }
        try {
            assertThat(withContext(io) { asked.await(WAIT_SECONDS, TimeUnit.SECONDS) }).isTrue()

            val ownRead = async(appIo) { "read" }
            assertThat(withTimeoutOrNull(WAIT_SECONDS.seconds) { ownRead.await() }).isEqualTo("read")
            stuck.forEach { it.cancel() }
            assertThat(withContext(io) { cancelled.await(WAIT_SECONDS, TimeUnit.SECONDS) }).isTrue()
        } finally {
            testIsOver.countDown()
        }
    }

    private companion object {
        val FILE: Uri = Uri.parse("content://com.example.cloud.documents/files/Trail.gpx")
        val MISSING: Uri = Uri.parse("content://com.example.cloud.documents/files/Missing.gpx")
        const val WAIT_SECONDS = 20L

        /** How many threads `Dispatchers.IO` has unless told otherwise. */
        const val APP_IO_THREADS = 64
    }
}
