package app.openhikes.shell

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CameraCaptureTempStore
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureRequest
import app.openhikes.core.map.PhotoCaptureRequestKind
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FileProviderRootsRule
import app.openhikes.waitUntilMainLooperShows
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoCaptureHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val fileProviderRoots = FileProviderRootsRule()

    @Test
    fun cameraCaptureResultDeliversToSavedTargetAfterStateRestorationAndDeletesTempFile() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        harness.mount(restorationTester)

        val hikeId = HikeId("hike-restore")
        val tempFile = harness.requestAndWriteCameraFile(hikeId, "place-7", token = 1L, payload = JPEG_A)
        val requestCode = requireNotNull(harness.registry.lastRequestCode)

        // Simulate Activity recreation while the external camera app is open.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        harness.dispatchCameraResult(requestCode, true)
        composeRule.waitUntilMainLooperShows {
            harness.deliveries.isNotEmpty()
        }

        assertThat(harness.deliveries).hasSize(1)
        val delivered = harness.deliveries.single()
        assertThat(delivered.hikeId).isEqualTo(hikeId)
        assertThat(delivered.placeId).isEqualTo("place-7")
        assertThat(delivered.bytes).isEqualTo(JPEG_A)
        assertThat(delivered.capturedAtMillis).isEqualTo(harness.clockMillis)
        assertThat(harness.isBusy).isFalse()
        assertThat(tempFile.exists()).isFalse()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(harness.deliveries).hasSize(1)
    }

    @Test
    fun aClockChangedWhileTheCameraWasOpenIsToldOfThePhotoAlsoAfterRecreation() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        harness.mount(restorationTester)

        for ((index, movedMillis) in listOf(0L, 2_000L, -3_600_000L, 600_000L).withIndex()) {
            harness.requestAndWriteCameraFile(HikeId("hike-$index"), null, token = index + 1L, payload = JPEG_A)
            val requestCode = requireNotNull(harness.registry.lastRequestCode)
            harness.clockOffsetMillis += movedMillis
            restorationTester.emulateSavedInstanceStateRestore()
            composeRule.waitForIdle()
            harness.dispatchCameraResult(requestCode, true)
            composeRule.waitUntilMainLooperShows { harness.deliveries.size == index + 1 }
        }

        assertThat(harness.deliveries.map { it.clockChanged }).containsExactly(false, false, true, true).inOrder()
    }

    @Test
    fun cameraCaptureSurvivesRecreationAfterSuccessDuringReadAndPreventsDoubleDelivery() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        val readGate = CompletableDeferred<ByteArray?>()
        var readCalls = 0
        harness.fileReader = {
            readCalls += 1
            readGate.await()
        }
        harness.mount(restorationTester)

        val hikeId = HikeId("hike-during-read")
        val tempFile = harness.requestAndWriteCameraFile(hikeId, "place-7", token = 1L, payload = JPEG_A)
        val requestCode = requireNotNull(harness.registry.lastRequestCode)

        harness.dispatchCameraResult(requestCode, true)
        composeRule.waitUntilMainLooperShows {
            readCalls == 1
        }
        assertThat(tempFile.exists()).isTrue()
        assertThat(harness.isBusy).isTrue()
        assertThat(harness.deliveries).isEmpty()

        // Recreate while the temporary original is actively being read.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(readCalls).isEqualTo(1)
        assertThat(tempFile.exists()).isTrue()
        assertThat(harness.isBusy).isTrue()
        assertThat(harness.deliveries).isEmpty()

        readGate.complete(JPEG_A)
        composeRule.waitUntilMainLooperShows {
            harness.deliveries.isNotEmpty()
        }

        assertThat(harness.deliveries).hasSize(1)
        val delivered = harness.deliveries.single()
        assertThat(delivered.hikeId).isEqualTo(hikeId)
        assertThat(delivered.placeId).isEqualTo("place-7")
        assertThat(delivered.bytes).isEqualTo(JPEG_A)
        assertThat(delivered.capturedAtMillis).isEqualTo(harness.clockMillis)
        assertThat(harness.isBusy).isFalse()
        assertThat(tempFile.exists()).isFalse()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(harness.deliveries).hasSize(1)
    }

    @Test
    fun cameraCaptureRetainsOriginalTargetWhenDifferentHikeCaptureCancelsDuringRead() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        val firstReadGate = CompletableDeferred<ByteArray?>()
        harness.fileReader = { firstReadGate.await() }
        harness.mount(restorationTester)

        val originalHike = HikeId("hike-original")
        val firstFile = harness.requestAndWriteCameraFile(originalHike, "place-1", token = 1L, payload = JPEG_A)
        val firstCode = requireNotNull(harness.registry.lastRequestCode)
        harness.dispatchCameraResult(firstCode, true)
        composeRule.waitUntilMainLooperShows {
            harness.isBusy
        }

        // Open a different hike, start a camera launch, and cancel it while the first read is active.
        harness.clockMillis = 2_000_000L
        val secondFile = harness.requestAndWriteCameraFile(
            hikeId = HikeId("hike-other"),
            placeId = "place-9",
            token = 2L,
            payload = JPEG_B
        )
        val secondCode = requireNotNull(harness.registry.lastRequestCode)
        harness.dispatchCameraResult(secondCode, false)
        composeRule.waitForIdle()

        assertThat(secondFile.exists()).isFalse()
        assertThat(firstFile.exists()).isTrue()
        assertThat(harness.isBusy).isTrue()

        firstReadGate.complete(JPEG_A)
        composeRule.waitUntilMainLooperShows {
            harness.deliveries.isNotEmpty()
        }

        val delivered = harness.deliveries.single()
        assertThat(delivered.hikeId).isEqualTo(originalHike)
        assertThat(delivered.placeId).isEqualTo("place-1")
        assertThat(delivered.capturedAtMillis).isEqualTo(1_781_500_000_000L)
        assertThat(firstFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.alerts).isEmpty()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(harness.deliveries).hasSize(1)
    }

    @Test
    fun cameraCancellationDeletesTempFileAndClearsBusyWithoutAlert() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        harness.mount(restorationTester)

        val tempFile = harness.requestAndWriteCameraFile(HikeId("hike-cancel"), "place-2", token = 1L, payload = JPEG_A)
        val requestCode = requireNotNull(harness.registry.lastRequestCode)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        harness.dispatchCameraResult(requestCode, false)
        composeRule.waitForIdle()

        assertThat(tempFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.deliveries).isEmpty()
        assertThat(harness.alerts).isEmpty()
    }

    @Test
    fun cameraReadFailureAndReadCancellationDeleteTempFileClearBusyAndReportAlert() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        var nextBehavior: () -> ByteArray? = { throw IOException("Read error") }
        harness.fileReader = { nextBehavior() }
        harness.mount(restorationTester)

        val ioFile = harness.requestAndWriteCameraFile(HikeId("hike-err"), null, token = 1L, payload = JPEG_A)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntilMainLooperShows {
            harness.alerts.size == 1
        }
        assertThat(ioFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.deliveries).isEmpty()
        assertThat(harness.alerts).containsExactly(PhotoCaptureAlert.CAMERA_SAVE_FAILED)

        nextBehavior = { ByteArray(0) }
        val emptyFile = harness.requestAndWriteCameraFile(HikeId("hike-empty"), null, token = 2L, payload = JPEG_A)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntilMainLooperShows {
            harness.alerts.size == 2
        }
        assertThat(emptyFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()

        nextBehavior = { throw CancellationException("Interrupted read") }
        val canceledFile = harness.requestAndWriteCameraFile(HikeId("hike-cxl"), null, token = 3L, payload = JPEG_A)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntilMainLooperShows {
            harness.alerts.size == 3
        }
        assertThat(canceledFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        assertThat(harness.deliveries).isEmpty()
    }

    @Test
    fun interruptedReadWithFreshViewModelRecoversExistingFileAndReportsMissingFile() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        val firstGate = CompletableDeferred<ByteArray?>()
        var callCount = 0
        harness.fileReader = { file ->
            callCount += 1
            if (callCount == 1) firstGate.await() else file.readBytes()
        }
        harness.mount(restorationTester)

        val hikeId = HikeId("hike-recover")
        val tempFile = harness.requestAndWriteCameraFile(hikeId, "place-4", token = 1L, payload = JPEG_A)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntilMainLooperShows {
            callCount == 1
        }

        // Recreate with a fresh ViewModelStoreOwner while the old read is interrupted.
        val initialOwner = harness.viewModelStoreOwner
        harness.viewModelStoreOwner = TestViewModelStoreOwner()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitUntilMainLooperShows {
            harness.deliveries.size == 1
        }
        assertThat(harness.deliveries.single().hikeId).isEqualTo(hikeId)
        assertThat(harness.deliveries.single().bytes).isEqualTo(JPEG_A)
        assertThat(tempFile.exists()).isFalse()
        assertThat(harness.isBusy).isFalse()
        firstGate.complete(null)
        initialOwner.viewModelStore.clear()

        // When the temporary file disappeared before recovery, the new owner reports failure and clears busy.
        val secondGate = CompletableDeferred<ByteArray?>()
        harness.fileReader = { secondGate.await() }
        val missingFile = harness.requestAndWriteCameraFile(hikeId, "place-5", token = 2L, payload = JPEG_B)
        harness.dispatchCameraResult(requireNotNull(harness.registry.lastRequestCode), true)
        composeRule.waitUntilMainLooperShows {
            harness.isBusy
        }
        missingFile.delete()
        val secondOwner = harness.viewModelStoreOwner
        harness.viewModelStoreOwner = TestViewModelStoreOwner()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitUntilMainLooperShows {
            harness.alerts.size == 1
        }
        assertThat(harness.isBusy).isFalse()
        secondGate.complete(null)
        secondOwner.viewModelStore.clear()
    }

    @Test
    fun libraryPickerResultDeliversToSavedTargetAfterStateRestoration() {
        val harness = ShellCameraHarness(composeRule)
        val restorationTester = StateRestorationTester(composeRule)
        harness.mount(restorationTester)

        val hikeId = HikeId("hike-picker")
        harness.pendingRequest = PhotoCaptureRequest(
            token = 2L,
            kind = PhotoCaptureRequestKind.LIBRARY,
            subject = PhotoCaptureSubject(routeKey = "hike-detail", depth = 1, hikeId = hikeId, placeId = "place-9")
        )
        composeRule.waitForIdle()
        val requestCode = requireNotNull(harness.registry.lastRequestCode)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val uris = listOf("content://media/picker/101".toUri(), "content://media/picker/102".toUri())
        composeRule.runOnUiThread { harness.registry.dispatchDeferredResult(requestCode, uris) }
        composeRule.waitForIdle()

        assertThat(harness.pickedResult?.first).isEqualTo(hikeId)
        assertThat(harness.pickedResult?.second).isEqualTo("place-9")
        assertThat(harness.pickedResult?.third).containsExactly(
            "content://media/picker/101",
            "content://media/picker/102"
        ).inOrder()
    }

    @Test
    fun aLibraryPickerThatDoesNotOpenIsSaidAndTheNextRequestPicks() {
        val harness = ShellCameraHarness(composeRule)
        harness.mount(StateRestorationTester(composeRule))
        val hikeId = HikeId("hike-no-picker")
        fun request(token: Long) = PhotoCaptureRequest(
            token = token,
            kind = PhotoCaptureRequestKind.LIBRARY,
            subject = PhotoCaptureSubject(routeKey = "hike-detail", depth = 1, hikeId = hikeId, placeId = null)
        )

        harness.registry.refusal = ActivityNotFoundException("No picker")
        harness.pendingRequest = request(token = 1L)
        composeRule.waitForIdle()
        assertThat(harness.alerts).containsExactly(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
        assertThat(harness.pendingRequest).isNull()

        harness.registry.refusal = null
        harness.pendingRequest = request(token = 2L)
        composeRule.waitForIdle()
        val requestCode = requireNotNull(harness.registry.lastRequestCode)
        composeRule.runOnUiThread {
            harness.registry.dispatchDeferredResult(requestCode, listOf("content://media/picker/7".toUri()))
        }
        composeRule.waitForIdle()
        assertThat(harness.pickedResult?.first).isEqualTo(hikeId)
        assertThat(harness.alerts).hasSize(1)
    }

    private data class CapturedDelivery(
        val hikeId: HikeId,
        val placeId: String?,
        val bytes: ByteArray,
        val capturedAtMillis: Long,
        val clockChanged: Boolean
    )

    private class TestViewModelStoreOwner : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    @Suppress("InjectDispatcher")
    private class ShellCameraHarness(private val composeRule: ComposeContentTestRule) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val captureDir = File(context.cacheDir, "camera_captures").apply { deleteRecursively() }
        val registry = DeferredActivityResultRegistry()
        val tempStore = CameraCaptureTempStore(captureDir, TestClock(), Dispatchers.IO)
        private val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
        var viewModelStoreOwner by mutableStateOf<ViewModelStoreOwner>(TestViewModelStoreOwner())
        var pendingRequest by mutableStateOf<PhotoCaptureRequest?>(null)
        var clockMillis = 1_781_500_000_000L
        var clockOffsetMillis = 1_781_400_000_000L
        var fileReader: suspend (File) -> ByteArray? = { it.readBytes() }
        val deliveries = mutableListOf<CapturedDelivery>()
        val alerts = mutableListOf<PhotoCaptureAlert>()
        var pickedResult: Triple<HikeId, String?, List<String>>? = null
        var isBusy: Boolean = false

        fun mount(restorationTester: StateRestorationTester) {
            restorationTester.setContent {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides registryOwner,
                    LocalViewModelStoreOwner provides viewModelStoreOwner
                ) {
                    PhotoCaptureHost(
                        pendingRequest = pendingRequest,
                        alert = null,
                        callbacks = PhotoCaptureHostCallbacks(
                            onConsumeRequest = { pendingRequest = null },
                            onCameraPhotoCaptured = { hikeId, placeId, bytes, capturedAt, clockChanged ->
                                deliveries.add(CapturedDelivery(hikeId, placeId, bytes, capturedAt, clockChanged))
                            },
                            onCameraCaptureFailed = { alerts.add(it) },
                            onLibraryPhotosPicked = { hikeId, placeId, uris ->
                                pickedResult = Triple(hikeId, placeId, uris)
                            },
                            onDismissAlert = {},
                            onCameraCaptureBusyChanged = { isBusy = it },
                            clockOffsetMillisProvider = { clockOffsetMillis }
                        ),
                        tempStore = tempStore,
                        fileReader = { file -> fileReader(file) },
                        clockMillisProvider = { clockMillis }
                    )
                }
            }
        }

        fun requestAndWriteCameraFile(hikeId: HikeId, placeId: String?, token: Long, payload: ByteArray): File {
            pendingRequest = PhotoCaptureRequest(
                token = token,
                kind = PhotoCaptureRequestKind.CAMERA,
                subject = PhotoCaptureSubject(routeKey = "detail", depth = 2, hikeId = hikeId, placeId = placeId)
            )
            composeRule.waitForIdle()
            val launchedUri = registry.lastInput as Uri
            return File(captureDir, requireNotNull(launchedUri.lastPathSegment)).apply {
                writeBytes(payload)
            }
        }

        fun dispatchCameraResult(requestCode: Int, success: Boolean) {
            composeRule.runOnUiThread { registry.dispatchDeferredResult(requestCode, success) }
        }
    }

    private class DeferredActivityResultRegistry : ActivityResultRegistry() {
        var lastRequestCode: Int? = null
            private set
        var lastInput: Any? = null
            private set
        var refusal: RuntimeException? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            refusal?.let { throw it }
            lastRequestCode = requestCode
            lastInput = input
        }

        fun <O> dispatchDeferredResult(requestCode: Int, result: O) {
            dispatchResult(requestCode, result)
        }
    }

    private companion object {
        val JPEG_A = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x42)
        val JPEG_B = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x99.toByte())
    }
}
