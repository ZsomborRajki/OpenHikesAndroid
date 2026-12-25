package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileDescriptor
import java.io.SyncFailedException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What the store asks the disk to keep, and in which order. That the disk then keeps it through a
 * power loss is the platform's part, which no test here can show.
 */
@RunWith(RobolectricTestRunner::class)
class DiskHikePhotoStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val photos: File
        get() = File(temp.root, "photos")
    private val original: File
        get() = File(photos, PHOTO.fileName)
    private val thumbnail: File
        get() = File(File(photos, HikePhotoStore.THUMBNAILS_DIR_NAME), PHOTO.thumbnailFileName)

    @Test
    fun anOriginalIsSyncedWholeBeforeItTakesItsNameAndItsNameBeforeTheWriteIsDone() = runTest {
        val steps = mutableListOf<String>()
        val store = store(
            syncFile = { descriptor ->
                assertThat(descriptor.valid()).isTrue()
                val unnamed = photoFiles().single()
                assertThat(unnamed.name).isNotEqualTo(original.name)
                assertThat(unnamed.readBytes()).isEqualTo(BYTES)
                steps += "bytes"
            },
            syncDirectory = { directory ->
                steps += if (original.exists()) "name in ${directory.name}" else "folder in ${directory.name}"
            }
        )

        val written = store.writeOriginal(PHOTO.id, BYTES, PHOTO.pathExtension).getOrThrow()

        assertThat(steps).containsExactly("folder in ${temp.root.name}", "bytes", "name in ${photos.name}").inOrder()
        assertThat(written).isEqualTo(original)
        assertThat(photoFiles()).containsExactly(original)
        assertThat(original.readBytes()).isEqualTo(BYTES)
    }

    @Test
    fun anImportWaitsForASweepThatAlreadyStartedReadingRows() = runTest {
        val disk = store()
        val steps = mutableListOf<String>()

        disk.reclaimOrphans(
            loadPhotos = {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    disk.withArchiveWrites { steps += "write" }
                }
                steps += "snapshot"
                emptyList()
            },
            nowEpochMillis = HikePhotoStore.ORPHAN_GRACE_PERIOD_MILLIS
        )
        testScheduler.runCurrent()

        assertThat(steps).containsExactly("snapshot", "write").inOrder()
    }

    @Test
    fun aNewProcessSweepsAnArchiveOriginalLeftWithoutARow() = runTest {
        val disk = store()
        disk.withArchiveWrites {
            disk.writeOriginal(PHOTO.id, BYTES, PHOTO.pathExtension).getOrThrow()
            check(original.setLastModified(1L))
        }

        val removed = store().reclaimOrphans({ emptyList() }, HikePhotoStore.ORPHAN_GRACE_PERIOD_MILLIS + 1L)

        assertThat(removed).isEqualTo(1)
        assertThat(original.exists()).isFalse()
    }

    @Test
    fun aSyncThatFailsIsAFailedWriteThatLeavesNothingNewBehind() = runTest {
        val refusal = SyncFailedException("No space left on device")
        val full = store(syncFile = { throw refusal })

        assertThat(full.writeOriginal(PHOTO.id, BYTES, PHOTO.pathExtension).exceptionOrNull())
            .isSameInstanceAs(refusal)
        assertThat(photoFiles()).isEmpty()

        original.writeBytes(OLDER_BYTES)
        assertThat(full.writeOriginal(PHOTO.id, BYTES, PHOTO.pathExtension).isFailure).isTrue()
        assertThat(photoFiles()).containsExactly(original)
        assertThat(original.readBytes()).isEqualTo(OLDER_BYTES)
    }

    /** A power loss can leave it without its bytes: empty, or holding only zeros. */
    @Test
    fun aThumbnailIsNotSyncedAndIsDrawnAgainWhenItsBytesAreGone() = runTest {
        store().writeOriginal(PHOTO.id, SeededPhotoGenerator.generateJpeg(1), PHOTO.pathExtension).getOrThrow()
        val drawn = drawThumbnailAfterRestart()
        assertThat(drawn).isNotEmpty()
        assertThat(thumbnail.readBytes()).isEqualTo(drawn)

        for (lost in listOf(ByteArray(0), ByteArray(drawn.size))) {
            thumbnail.writeBytes(lost)

            assertThat(drawThumbnailAfterRestart()).isEqualTo(drawn)
            assertThat(thumbnail.readBytes()).isEqualTo(drawn)
        }
    }

    /** A store of its own has nothing in memory, as after a restart. */
    private suspend fun TestScope.drawThumbnailAfterRestart(): ByteArray = requireNotNull(
        store(syncFile = { error("Synced") }, syncDirectory = { error("Synced") }).readOrBuildThumbnailBytes(PHOTO)
    )

    private fun photoFiles(): List<File> = photos.listFiles().orEmpty().filter(File::isFile)

    private fun TestScope.store(
        syncFile: (FileDescriptor) -> Unit = {},
        syncDirectory: (File) -> Unit = {}
    ): HikePhotoStore {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return DiskHikePhotoStore(photos, dispatcher, dispatcher, syncFile, syncDirectory)
    }

    private companion object {
        val PHOTO = HikePhoto(id = "photo", hikeId = HikeId("hike"), capturedAtEpochMillis = 0L)
        val BYTES = byteArrayOf(1, 2, 3)
        val OLDER_BYTES = byteArrayOf(4, 5)
    }
}
