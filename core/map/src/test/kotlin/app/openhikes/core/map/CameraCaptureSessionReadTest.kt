package app.openhikes.core.map

import app.openhikes.core.data.CameraCaptureTempStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CameraCaptureSessionReadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultReadCameraCaptureBytesEnforcesSyntheticBudget() = runTest {
        val exact = tempFolder.newFile("exact-capture.jpg").apply { writeBytes(ByteArray(64) { 0x22 }) }
        val oversized = tempFolder.newFile("oversized-capture.jpg").apply { writeBytes(ByteArray(65) { 0x33 }) }
        val empty = tempFolder.newFile("empty-capture.jpg").apply { writeBytes(ByteArray(0)) }

        assertThat(defaultReadCameraCaptureBytes(exact, maxBytes = 64)).hasLength(64)
        assertThat(defaultReadCameraCaptureBytes(oversized, maxBytes = 64)).isNull()
        assertThat(defaultReadCameraCaptureBytes(empty, maxBytes = 64)).isNull()
    }

    @Test
    fun oversizedCaptureFailsCleanlyDeletesTempFileAndClearsBusyState() = runTest {
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val oversized = tempFolder.newFile("too-large.jpg").apply { writeBytes(ByteArray(65) { 0x44 }) }
        val owner = CameraCaptureSessionOwner(scope = this)
        val capture = AcceptedCameraCapture(
            captureId = "cap-oversized",
            hikeId = "hike-1",
            placeId = null,
            filePath = oversized.absolutePath,
            capturedAtEpochMillis = 1_780_000_000_000L
        )

        owner.acceptCapture(capture) { file ->
            CameraCaptureTempStore.readCaptureBytes(file, ioDispatcher = ioDispatcher, maxBytes = 64)
        }
        testScheduler.advanceUntilIdle()

        val delivery = owner.consumeDelivery("cap-oversized")
        assertThat(delivery).isInstanceOf(CameraCaptureDelivery.Failed::class.java)
        assertThat(oversized.exists()).isFalse()
        assertThat(owner.isBusy.value).isFalse()
    }
}
