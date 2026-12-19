package app.openhikes.core.data

import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CameraCaptureTempStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sweepAbandonedDeletesExpiredFilesWithoutTouchingActiveOrFreshCaptures() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val nowMillis = 1_780_000_000_000L
        val clock = TestClock(nowMillis)
        val rootDir = tempFolder.newFolder("camera_captures")
        val store = CameraCaptureTempStore(rootDir = rootDir, clock = clock, ioDispatcher = dispatcher)

        val activeOld = store.createCaptureFile("capture").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(nowMillis - 2 * CameraCaptureTempStore.ABANDONED_GRACE_PERIOD_MILLIS)
        }
        val freshInactive = File(rootDir, "place-fresh.jpg").apply {
            writeBytes(byteArrayOf(4, 5, 6))
            setLastModified(nowMillis - 10_000L)
        }
        val staleAbandoned = File(rootDir, "capture-stale.jpg").apply {
            writeBytes(byteArrayOf(7, 8, 9))
            setLastModified(nowMillis - CameraCaptureTempStore.ABANDONED_GRACE_PERIOD_MILLIS - 1L)
        }
        val futureAbandoned = File(rootDir, "place-future.jpg").apply {
            writeBytes(byteArrayOf(10, 11, 12))
            setLastModified(nowMillis + CameraCaptureTempStore.ABANDONED_GRACE_PERIOD_MILLIS + 1L)
        }

        val removed = store.sweepAbandoned()

        assertThat(removed).isEqualTo(2)
        assertThat(activeOld.exists()).isTrue()
        assertThat(freshInactive.exists()).isTrue()
        assertThat(staleAbandoned.exists()).isFalse()
        assertThat(futureAbandoned.exists()).isFalse()

        store.unmarkActive(activeOld)
        val secondRemoved = store.sweepAbandoned()
        assertThat(secondRemoved).isEqualTo(1)
        assertThat(activeOld.exists()).isFalse()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun readBytesReturnsNullForEmptyOrMissingAndPropagatesCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempFolder.newFolder("camera_captures_read")
        val store = CameraCaptureTempStore(rootDir = rootDir, clock = TestClock(), ioDispatcher = dispatcher)

        val emptyFile = File(rootDir, "empty.jpg").apply { writeBytes(ByteArray(0)) }
        val missingFile = File(rootDir, "missing.jpg")
        val validFile = File(rootDir, "valid.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) }

        assertThat(store.readBytes(emptyFile)).isNull()
        assertThat(store.readBytes(missingFile)).isNull()
        assertThat(store.readBytes(validFile)).isEqualTo(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))

        val gate = CompletableDeferred<Unit>()
        var caughtCancellation = false
        val job = launch {
            try {
                gate.await()
                store.readBytes(validFile)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        runCurrent()
        job.cancel()
        runCurrent()
        assertThat(caughtCancellation).isTrue()
    }

    @Test
    fun readBytesEnforcesSyntheticBudgetForExactAndOversizedCameraFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempFolder.newFolder("camera_captures_budget")
        val store = CameraCaptureTempStore(
            rootDir = rootDir,
            clock = TestClock(),
            ioDispatcher = dispatcher,
            maxCaptureBytes = 64
        )
        val exactBytes = ByteArray(64) { index -> (index + 1).toByte() }
        val exactFile = File(rootDir, "exact.jpg").apply { writeBytes(exactBytes) }
        val oversizedFile = File(rootDir, "oversized.jpg").apply { writeBytes(ByteArray(65) { 0x7F }) }

        assertThat(store.readBytes(exactFile)).isEqualTo(exactBytes)
        assertThat(store.readBytes(oversizedFile)).isNull()
    }
}
