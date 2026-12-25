package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A launch on temporary storage keeps its photos in a folder of its own, so a stand-in hike whose
 * photo shares an ID with one the kept library holds (a restored backup's, a Wikimedia Commons
 * copy of a shared hike's) never overwrites or deletes the kept file.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryHikePhotoStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.cacheDir, "library_photo_store_${UUID.randomUUID()}")
    private val kept = File(root, "kept").apply { mkdirs() }
    private val temporary = File(root, "temporary")
    private val photo = HikePhoto(id = "shared-photo", hikeId = HikeId("shared-link-hike"), capturedAtEpochMillis = 0L)

    private fun store(state: LibraryStorageState, dispatcher: TestDispatcher) = LibraryHikePhotoStore(
        libraryStorage = LibraryStorage { state },
        durableDirectory = kept,
        temporaryDirectory = temporary,
        ioDispatcher = dispatcher,
        defaultDispatcher = dispatcher
    )

    @Test
    fun aTemporaryLaunchWritesAndDeletesOnlyInItsOwnFolder() = runTest {
        val keptFile = File(kept, photo.fileName).apply { writeBytes(KEPT_BYTES) }
        temporary.mkdirs()
        val leftOver = File(temporary, "from-an-earlier-launch.jpg").apply { writeBytes(byteArrayOf(9)) }
        val store = store(LibraryStorageState.TEMPORARY, UnconfinedTestDispatcher(testScheduler))

        assertThat(store.readOriginalBytes(photo)).isNull()
        assertThat(leftOver.exists()).isFalse()
        assertThat(store.writeOriginal(photo.id, STAND_IN_BYTES, photo.pathExtension).isSuccess).isTrue()
        assertThat(store.readOriginalBytes(photo)).isEqualTo(STAND_IN_BYTES)
        store.deleteFiles(photo)

        assertThat(keptFile.readBytes()).isEqualTo(KEPT_BYTES)
        assertThat(File(temporary, photo.fileName).exists()).isFalse()
    }

    @Test
    fun aTemporaryLaunchStillCountsWhatTheKeptPhotosTake() = runTest {
        File(kept, photo.fileName).writeBytes(KEPT_BYTES)
        val store = store(LibraryStorageState.TEMPORARY, UnconfinedTestDispatcher(testScheduler))

        assertThat(store.totalStorageBytes()).isEqualTo(KEPT_BYTES.size.toLong())
        assertThat(File(kept, photo.fileName).readBytes()).isEqualTo(KEPT_BYTES)
    }

    @Test
    fun aDurableLaunchUsesTheKeptFolder() = runTest {
        File(kept, photo.fileName).writeBytes(KEPT_BYTES)
        val store = store(LibraryStorageState.DURABLE, UnconfinedTestDispatcher(testScheduler))

        assertThat(store.readOriginalBytes(photo)).isEqualTo(KEPT_BYTES)
        assertThat(temporary.exists()).isFalse()
    }

    /** Those hikes went with the temporary launch, so no launch after it can show the photos again. */
    @Test
    fun aDurableLaunchDeletesWhatATemporaryOneLeftAndNoKeptPhoto() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val keptFile = File(kept, photo.fileName).apply { writeBytes(KEPT_BYTES) }
        store(LibraryStorageState.TEMPORARY, dispatcher)
            .writeOriginal(photo.id, STAND_IN_BYTES, photo.pathExtension).getOrThrow()
        assertThat(File(temporary, photo.fileName).exists()).isTrue()

        // The launch's own sweep of orphaned photos is the first to ask for the store.
        store(LibraryStorageState.DURABLE, dispatcher).reclaimOrphans(
            claimedFileNames = setOf(photo.fileName),
            claimedThumbnailNames = emptySet(),
            nowEpochMillis = keptFile.lastModified(),
            gracePeriodMillis = 0L
        )

        assertThat(temporary.exists()).isFalse()
        assertThat(keptFile.readBytes()).isEqualTo(KEPT_BYTES)
    }

    private companion object {
        val KEPT_BYTES = byteArrayOf(1, 2, 3)
        val STAND_IN_BYTES = byteArrayOf(4, 5, 6)
    }
}
