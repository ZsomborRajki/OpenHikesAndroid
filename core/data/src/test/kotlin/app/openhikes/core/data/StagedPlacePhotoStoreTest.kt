package app.openhikes.core.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.createBitmap
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StagedPlacePhotoStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stagesPickedAndCameraPhotosToDiskWithBoundedPreviewsAndEnforcesLimits() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempFolder.newFolder("staged_place_photos")
        val photoFileIo = TestPhotoFileIo()
        val largeJpeg = encodeTestJpeg(width = 1200, height = 800)
        val cameraJpeg = encodeTestJpeg(width = 900, height = 600)
        val oversized = ByteArray(1025) { 0x2A }
        photoFileIo.pickedByUri["content://media/picker/0/local/1"] = PickedImagePayload(largeJpeg, "media:1")
        photoFileIo.pickedByUri["content://media/picker/0/local/empty"] = PickedImagePayload(ByteArray(0), "media:2")
        photoFileIo.pickedByUri["content://media/picker/0/local/big"] = PickedImagePayload(oversized, "media:3")

        val store = DiskStagedPlacePhotoStore(
            rootDir = rootDir,
            photoFileIo = photoFileIo,
            cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            maxImageBytes = maxOf(largeJpeg.size, cameraJpeg.size)
        )

        val picked = store.stagePickedUri(newId(), "content://media/picker/0/local/1")
        assertThat(picked).isNotNull()
        assertThat(picked!!.assetLocalIdentifier).isEqualTo("media:1")
        assertThat(picked.byteCount).isEqualTo(largeJpeg.size.toLong())
        assertThat(store.isActive(picked.id)).isTrue()
        assertThat(store.fileForId(picked.id).isFile).isTrue()
        assertThat(store.readOriginalBytes(picked.id)).isEqualTo(largeJpeg)

        val previewBytes = requireNotNull(picked.previewBytes)
        val decodedPreview = requireNotNull(BitmapFactory.decodeByteArray(previewBytes, 0, previewBytes.size))
        assertThat(maxOf(decodedPreview.width, decodedPreview.height))
            .isAtMost(StagedPlacePhotoStore.PREVIEW_MAX_EDGE_PX)
        decodedPreview.recycle()

        val camera = store.stageCameraBytes(newId(), cameraJpeg)
        assertThat(camera).isNotNull()
        assertThat(camera!!.assetLocalIdentifier).isNull()
        assertThat(store.readOriginalBytes(camera.id)).isEqualTo(cameraJpeg)

        // Empty, unreadable, and oversized inputs fail without leaving temp files behind.
        val tightStore = DiskStagedPlacePhotoStore(
            rootDir = tempFolder.newFolder("tight_staged"),
            photoFileIo = photoFileIo,
            cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            maxImageBytes = 1024
        )
        assertThat(tightStore.stagePickedUri(newId(), "content://media/picker/0/local/empty")).isNull()
        assertThat(tightStore.stagePickedUri(newId(), "content://media/picker/0/local/missing")).isNull()
        assertThat(tightStore.stagePickedUri(newId(), "content://media/picker/0/local/big")).isNull()
        assertThat(tightStore.stageCameraBytes(newId(), ByteArray(0))).isNull()
        assertThat(tightStore.stageCameraBytes(newId(), oversized)).isNull()
        assertThat(tightStore.sweepAbandoned()).isEqualTo(0)
    }

    @Test
    fun keepsStagedOriginalsWhenPreviewEncodingRunsOutOfMemory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val original = encodeTestJpeg(width = 40, height = 30)
        val uri = "content://media/picker/0/local/1"
        val photoFileIo = TestPhotoFileIo().apply {
            pickedByUri[uri] = PickedImagePayload(original, "media:1")
        }
        val store = DiskStagedPlacePhotoStore(
            rootDir = tempFolder.newFolder("staged_without_preview"),
            photoFileIo = photoFileIo,
            cleanupScope = backgroundScope,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            previewRenderer = { throw OutOfMemoryError("Preview allocation failed") }
        )

        val picked = requireNotNull(store.stagePickedUri(newId(), uri))
        val camera = requireNotNull(store.stageCameraBytes(newId(), original))

        for (staged in listOf(picked, camera)) {
            assertThat(staged.previewBytes).isNull()
            assertThat(store.isActive(staged.id)).isTrue()
            assertThat(store.readOriginalBytes(staged.id)).isEqualTo(original)
        }
    }

    @Test
    fun deleteReleaseAndSweepAbandonedRemoveOnlyInactiveFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempFolder.newFolder("staged_cleanup")
        val photoFileIo = TestPhotoFileIo()
        val store = DiskStagedPlacePhotoStore(
            rootDir = rootDir,
            photoFileIo = photoFileIo,
            cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            previewRenderer = { null }
        )

        val keep = requireNotNull(store.stageCameraBytes(newId(), TINY_JPEG))
        val singleDelete = requireNotNull(store.stageCameraBytes(newId(), TINY_JPEG))
        val bulkReleaseA = requireNotNull(store.stageCameraBytes(newId(), TINY_JPEG))
        val bulkReleaseB = requireNotNull(store.stageCameraBytes(newId(), TINY_JPEG))
        val unrelated = File(rootDir, "staged-other").apply { mkdir() }
        val deadProcessLeftover = File(rootDir, "staged-dead-process-id.img").apply { writeBytes(TINY_JPEG) }

        store.delete(singleDelete.id)
        assertThat(store.fileForId(singleDelete.id).exists()).isFalse()
        assertThat(store.isActive(singleDelete.id)).isFalse()
        assertThat(store.fileForId(keep.id).exists()).isTrue()

        store.releaseInBackground(listOf(bulkReleaseA.id, bulkReleaseB.id))
        advanceUntilIdle()
        assertThat(store.fileForId(bulkReleaseA.id).exists()).isFalse()
        assertThat(store.fileForId(bulkReleaseB.id).exists()).isFalse()
        assertThat(store.fileForId(keep.id).exists()).isTrue()

        // Sweep deletes the dead-process leftover without touching the live active draft file.
        val swept = store.sweepAbandoned()
        assertThat(swept).isEqualTo(1)
        assertThat(deadProcessLeftover.exists()).isFalse()
        assertThat(unrelated.isDirectory).isTrue()
        assertThat(store.fileForId(keep.id).exists()).isTrue()

        // Simulating a later launch: a fresh store instance has no active IDs, so sweep removes the leftover.
        val nextLaunchStore = DiskStagedPlacePhotoStore(
            rootDir = rootDir,
            photoFileIo = photoFileIo,
            cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            previewRenderer = { null }
        )
        assertThat(nextLaunchStore.sweepAbandoned()).isEqualTo(1)
        assertThat(store.fileForId(keep.id).exists()).isFalse()
    }

    @Test
    fun photosOfARestoredDraftAreReclaimedFromTheProcessBefore() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempFolder.newFolder("staged_reclaim")
        fun aProcess(previewRenderer: (File) -> ByteArray?) = DiskStagedPlacePhotoStore(
            rootDir = rootDir,
            photoFileIo = TestPhotoFileIo(),
            cleanupScope = backgroundScope,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            previewRenderer = previewRenderer
        )
        val earlier = aProcess { null }
        val ofTheDraft = requireNotNull(earlier.stageCameraBytes(newId(), TINY_JPEG))
        val ofNoDraft = requireNotNull(earlier.stageCameraBytes(newId(), TINY_JPEG))

        val store = aProcess(File::readBytes)
        store.reclaim(listOf(ofTheDraft.id, "committed"))

        assertThat(store.sweepAbandoned()).isEqualTo(1)
        assertThat(store.restore(ofNoDraft.id)).isNull()
        assertThat(store.restore("committed")).isNull()
        assertThat(store.restore(ofTheDraft.id)).isNotNull()
        assertThat(store.readOriginalBytes(ofTheDraft.id)).isEqualTo(TINY_JPEG)
        assertThat(store.drawPreview(ofTheDraft.id)).isEqualTo(TINY_JPEG)
        assertThat(aProcess { throw IOException("No such file") }.drawPreview("committed")).isNull()
    }

    @Test
    fun aPhotoIsThereOnlyOnceItsCopyIsWhole() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempFolder.newFolder("staged_partial")
        val restOfTheFile = CompletableDeferred<Unit>()
        val slowIo = object : PhotoFileIo by TestPhotoFileIo() {
            override suspend fun copyPickedUriToFile(uriString: String, destination: File): PickedImageFileResult {
                destination.writeBytes(TINY_JPEG.copyOf(2))
                restOfTheFile.await()
                destination.writeBytes(TINY_JPEG)
                return PickedImageFileResult(byteCount = TINY_JPEG.size.toLong(), assetLocalIdentifier = null)
            }
        }
        fun aProcess() = DiskStagedPlacePhotoStore(
            rootDir = rootDir,
            photoFileIo = slowIo,
            cleanupScope = backgroundScope,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            previewRenderer = { null }
        )
        val store = aProcess()
        val finished = newId()
        val abandoned = newId()

        val copy = async { store.stagePickedUri(finished, "content://media/picker/0/local/1") }
        val left = launch { store.stagePickedUri(abandoned, "content://media/picker/0/local/2") }
        runCurrent()

        assertThat(store.restore(finished)).isNull()
        assertThat(rootDir.list()).hasLength(2)
        // The sweep of this launch leaves a copy that is still running alone.
        assertThat(store.sweepAbandoned()).isEqualTo(0)
        left.cancelAndJoin()
        assertThat(rootDir.list()).hasLength(1)

        // What a process leaves of a copy it was ended in goes with the draft, or with the next sweep.
        File(rootDir, "staged-$abandoned.part").writeBytes(TINY_JPEG)
        store.releaseInBackground(listOf(abandoned))
        runCurrent()
        assertThat(rootDir.list()).hasLength(1)

        restOfTheFile.complete(Unit)
        assertThat(copy.await()?.id).isEqualTo(finished)
        assertThat(store.restore(finished)).isNotNull()
        assertThat(store.readOriginalBytes(finished)).isEqualTo(TINY_JPEG)
        assertThat(rootDir.list()).hasLength(1)
        File(rootDir, "staged-$abandoned.part").writeBytes(TINY_JPEG)
        assertThat(aProcess().sweepAbandoned()).isEqualTo(2)
    }

    @Test
    fun aPickAndItsIdentityAreReclaimedAndCleanedUpTogether() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val root = tempFolder.newFolder("staged_pick")
        val picker = TestPhotoFileIo()
        val uri = "content://media/picker/0/local/7"
        picker.pickedByUri[uri] = PickedImagePayload(TINY_JPEG, "media:7")
        fun process() = DiskStagedPlacePhotoStore(root, picker, backgroundScope, dispatcher, previewRenderer = { null })
        val earlier = process()
        val keep = requireNotNull(earlier.stagePickedUri(newId(), uri))
        val damaged = requireNotNull(earlier.stagePickedUri(newId(), uri))
        val interrupted = requireNotNull(earlier.stagePickedUri(newId(), uri))
        // Recreate a process death just before the rename and a truncated identity record.
        val partial = File(root, "staged-${interrupted.id}.part")
        check(requireNotNull(earlier.fileForId(interrupted.id).parentFile).renameTo(partial))
        File(earlier.fileForId(damaged.id).parentFile, "asset").writeBytes(byteArrayOf(0))

        val restored = process()
        assertThat(restored.stagePickedUri(keep.id, "missing")).isNull()
        restored.reclaim(listOf(keep.id, damaged.id))
        assertThat(restored.restore(interrupted.id)).isNull()
        assertThat(restored.restore(damaged.id)).isNull()
        assertThat(restored.sweepAbandoned()).isEqualTo(1)
        assertThat(partial.exists()).isFalse()
        assertThat(restored.restore(keep.id)).isEqualTo(keep)
        assertThat(restored.readOriginalBytes(keep.id)).isEqualTo(TINY_JPEG)
        restored.delete(damaged.id)
        restored.releaseInBackground(listOf(keep.id))
        runCurrent()
        assertThat(root.list()).isEmpty()
    }

    @Test
    fun completionMarkersStayWithTheirDraftAndAreSweptWithoutIt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val root = tempFolder.newFolder("staged_pick")
        val picker = TestPhotoFileIo()
        val uri = "content://media/picker/0/local/7"
        picker.pickedByUri[uri] = PickedImagePayload(TINY_JPEG, "media:7")
        fun process() = DiskStagedPlacePhotoStore(root, picker, backgroundScope, dispatcher, previewRenderer = { null })
        val earlier = process()
        val completed = requireNotNull(earlier.stagePickedUri(newId(), uri))
        earlier.releaseInBackground(listOf(completed.id), keepCompletion = true)
        runCurrent()
        assertThat(earlier.sweepAbandoned()).isEqualTo(0)
        assertThat(root.walk().filter { it.isFile }.map { it.length() }.toList()).containsExactly(0L)

        val restored = process()
        restored.reclaim(listOf(completed.id))
        assertThat(restored.sweepAbandoned()).isEqualTo(0)
        assertThat(restored.wasCompleted(completed.id)).isTrue()
        assertThat(restored.restore(completed.id)).isNull()
        assertThat(restored.readOriginalBytes(completed.id)).isNull()
        assertThat(process().sweepAbandoned()).isEqualTo(1)
        assertThat(root.list()).isEmpty()
    }

    @Test
    fun aBlockedCompletionMarkerLeavesThePickRecoverableUntilRelease() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val root = tempFolder.newFolder("staged_pick")
        val picker = TestPhotoFileIo()
        val uri = "content://media/picker/0/local/7"
        picker.pickedByUri[uri] = PickedImagePayload(TINY_JPEG, "media:7")
        val store = DiskStagedPlacePhotoStore(root, picker, backgroundScope, dispatcher, previewRenderer = { null })
        val pick = requireNotNull(store.stagePickedUri(newId(), uri))
        check(File(store.fileForId(pick.id).parentFile, "completed").mkdir())

        store.releaseInBackground(listOf(pick.id), keepCompletion = true)
        runCurrent()
        assertThat(store.wasCompleted(pick.id)).isFalse()
        assertThat(store.sweepAbandoned()).isEqualTo(0)
        assertThat(store.restore(pick.id)).isEqualTo(pick)
        assertThat(store.readOriginalBytes(pick.id)).isEqualTo(TINY_JPEG)

        store.releaseInBackground(listOf(pick.id))
        runCurrent()
        assertThat(root.list()).isEmpty()
    }

    private fun newId(): String = UUID.randomUUID().toString()

    private fun encodeTestJpeg(width: Int, height: Int): ByteArray {
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private companion object {
        val TINY_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x05)
    }
}
