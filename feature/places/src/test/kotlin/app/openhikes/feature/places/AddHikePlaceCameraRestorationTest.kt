package app.openhikes.feature.places

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CameraCaptureTempStore
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AddHikePlaceCameraRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun stagedCameraCaptureSurvivesStateRestorationAndDeletesTempFile() {
        val harness = PlaceCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        harness.mount(restorationTester)

        val tempFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        val requestCode = requireNotNull(harness.registry.lastRequestCode)
        assertThat(harness.isBusy).isTrue()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(harness.isBusy).isTrue()

        harness.dispatchCameraResult(requestCode, true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.stagedResults.isNotEmpty()
        }

        assertThat(harness.stagedResults).hasSize(1)
        assertThat(harness.stagedResults.single().first).isEqualTo(JPEG_PAYLOAD)
        assertThat(harness.stagedResults.single().second).isEqualTo(harness.clockMillis)
        assertThat(harness.isBusy).isFalse()
        assertThat(tempFile.exists()).isFalse()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(harness.stagedResults).hasSize(1)
    }

    @Test
    fun stagedCameraCaptureSurvivesRecreationDuringReadAndClearsBusy() {
        val harness = PlaceCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        val readGate = CompletableDeferred<ByteArray?>()
        var readCalls = 0
        harness.fileReader = {
            readCalls += 1
            readGate.await()
        }
        harness.mount(restorationTester)

        val tempFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        val requestCode = requireNotNull(harness.registry.lastRequestCode)

        harness.dispatchCameraResult(requestCode, true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            readCalls == 1
        }
        assertThat(tempFile.exists()).isTrue()
        assertThat(harness.isBusy).isTrue()
        assertThat(harness.stagedResults).isEmpty()

        // Recreate while the temporary original is actively being read.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(readCalls).isEqualTo(1)
        assertThat(tempFile.exists()).isTrue()
        assertThat(harness.isBusy).isTrue()
        assertThat(harness.stagedResults).isEmpty()

        readGate.complete(JPEG_PAYLOAD)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.stagedResults.isNotEmpty()
        }

        assertThat(harness.stagedResults).hasSize(1)
        assertThat(harness.stagedResults.single().first).isEqualTo(JPEG_PAYLOAD)
        assertThat(harness.stagedResults.single().second).isEqualTo(harness.clockMillis)
        assertThat(harness.isBusy).isFalse()
        assertThat(tempFile.exists()).isFalse()
        assertThat(harness.failureCount).isEqualTo(0)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(harness.stagedResults).hasSize(1)
    }

    @Test
    fun cameraCancellationAndReadCancellationDeleteTempFileAndClearBusy() {
        val harness = PlaceCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        val readerBehavior: () -> ByteArray? = { throw CancellationException("Interrupted read") }
        harness.fileReader = { readerBehavior() }
        harness.mount(restorationTester)

        val canceledFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        val firstCode = requireNotNull(harness.registry.lastRequestCode)
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        harness.dispatchCameraResult(firstCode, false)
        composeRule.waitForIdle()
        assertThat(canceledFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.stagedResults).isEmpty()
        assertThat(harness.failureCount).isEqualTo(0)

        val interruptedFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.failureCount == 1
        }
        assertThat(interruptedFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.stagedResults).isEmpty()
    }

    @Test
    fun readFailureDeletesTempFileClearsBusyAndReportsFailure() {
        val harness = PlaceCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        var nextBehavior: () -> ByteArray? = { throw IOException("Read error") }
        harness.fileReader = { nextBehavior() }
        harness.mount(restorationTester)

        val ioFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.failureCount == 1
        }
        assertThat(ioFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.stagedResults).isEmpty()

        nextBehavior = { ByteArray(0) }
        val emptyFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.failureCount == 2
        }
        assertThat(emptyFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
    }

    @Test
    fun switchingHikesIsolatesCapturesAndAbandoningScreenCleansOnlyOwnFile() {
        val harness = PlaceCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        val readGate = CompletableDeferred<ByteArray?>()
        harness.fileReader = { readGate.await() }
        harness.mount(restorationTester)

        val otherActiveFile = harness.tempStore.createCaptureFile("capture").apply { writeBytes(JPEG_PAYLOAD) }
        val placeFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.isBusy
        }

        // Opening a different hike's place adder starts isolated and non-busy.
        val firstStore = harness.viewModelStoreOwner
        harness.isBusy = false
        harness.ownerKey = "hike-other:48.0:13.0"
        harness.viewModelStoreOwner = TestViewModelStoreOwner()
        composeRule.waitForIdle()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.stagedResults).isEmpty()

        // Abandoning the first place adder deletes its temp file without touching the shell's active capture.
        firstStore.viewModelStore.clear()
        assertThat(placeFile.exists()).isFalse()
        assertThat(otherActiveFile.exists()).isTrue()
        assertThat(harness.tempStore.isActive(otherActiveFile)).isTrue()
        readGate.complete(null)
    }

    @Test
    fun interruptedReadWithFreshViewModelRecoversExistingFileAndReportsMissingFile() {
        val harness = PlaceCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        val firstGate = CompletableDeferred<ByteArray?>()
        var callCount = 0
        harness.fileReader = { file ->
            callCount += 1
            if (callCount == 1) firstGate.await() else file.readBytes()
        }
        harness.mount(restorationTester)

        val tempFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            callCount == 1
        }

        val initialOwner = harness.viewModelStoreOwner
        harness.viewModelStoreOwner = TestViewModelStoreOwner()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.stagedResults.size == 1
        }
        assertThat(harness.stagedResults.single().first).isEqualTo(JPEG_PAYLOAD)
        assertThat(tempFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        firstGate.complete(null)
        initialOwner.viewModelStore.clear()

        val secondGate = CompletableDeferred<ByteArray?>()
        harness.fileReader = { secondGate.await() }
        val missingFile = harness.launchAndWriteCameraFile(JPEG_PAYLOAD)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.isBusy
        }
        missingFile.delete()
        val secondOwner = harness.viewModelStoreOwner
        harness.viewModelStoreOwner = TestViewModelStoreOwner()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitUntil(5_000L) {
            harness.idleMainLooper()
            harness.failureCount == 1
        }
        assertThat(harness.isBusy).isFalse()
        secondGate.complete(null)
        secondOwner.viewModelStore.clear()
    }

    private class TestViewModelStoreOwner : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    @Suppress("InjectDispatcher")
    private class PlaceCameraHarness(private val composeRule: ComposeContentTestRule) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val captureDir = File(context.cacheDir, "camera_captures").apply { deleteRecursively() }
        val registry = DeferredActivityResultRegistry()
        val tempStore = CameraCaptureTempStore(captureDir, TestClock(), Dispatchers.IO)
        private val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
        var viewModelStoreOwner by mutableStateOf<ViewModelStoreOwner>(TestViewModelStoreOwner())
        var ownerKey by mutableStateOf("hike-1:47.7:12.8")
        var clockMillis = 1_781_600_000_000L
        var fileReader: suspend (File) -> ByteArray? = { it.readBytes() }
        var capturedFile: File? = null
        val stagedResults = mutableListOf<Pair<ByteArray, Long?>>()
        var isBusy: Boolean = false
        var failureCount: Int = 0

        fun mount(restorationTester: StateRestorationTester) {
            restorationTester.setContent {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides registryOwner,
                    LocalViewModelStoreOwner provides viewModelStoreOwner
                ) {
                    val launchCamera = rememberPlaceCameraStagingAction(
                        onSetBusy = { isBusy = it },
                        onStageCameraPhoto = { bytes, capturedAt ->
                            stagedResults.add(bytes to capturedAt)
                        },
                        onCameraCaptureFailed = { failureCount += 1 },
                        ownerKey = ownerKey,
                        tempStore = tempStore,
                        fileReader = { file -> fileReader(file) },
                        clockMillisProvider = { clockMillis },
                        uriProvider = { _, file ->
                            capturedFile = file
                            Uri.fromFile(file)
                        }
                    )
                    TextButton(
                        onClick = launchCamera,
                        modifier = Modifier.testTag("launch-place-camera")
                    ) {
                        Text("Take Photo")
                    }
                }
            }
        }

        fun launchAndWriteCameraFile(payload: ByteArray): File {
            composeRule.onNodeWithTag("launch-place-camera").performClick()
            composeRule.waitForIdle()
            return requireNotNull(capturedFile).apply { writeBytes(payload) }
        }

        fun dispatchCameraResult(requestCode: Int, success: Boolean) {
            composeRule.runOnUiThread { registry.dispatchDeferredResult(requestCode, success) }
        }

        fun idleMainLooper() {
            shadowOf(context.mainLooper).idle()
        }
    }

    private class DeferredActivityResultRegistry : ActivityResultRegistry() {
        var lastRequestCode: Int? = null
            private set

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            lastRequestCode = requestCode
        }

        fun <O> dispatchDeferredResult(requestCode: Int, result: O) {
            dispatchResult(requestCode, result)
        }
    }

    private companion object {
        val JPEG_PAYLOAD = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x55)
    }
}
