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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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

    private companion object {
        val FILE: Uri = Uri.parse("content://com.example.cloud.documents/files/Trail.gpx")
        val MISSING: Uri = Uri.parse("content://com.example.cloud.documents/files/Missing.gpx")
        const val WAIT_SECONDS = 20L
    }
}
