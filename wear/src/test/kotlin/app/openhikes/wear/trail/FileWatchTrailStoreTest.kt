package app.openhikes.wear.trail

import app.openhikes.core.model.WatchTrailShelf
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FileWatchTrailStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aShelfSurvivesARestartAndNothingStaysOnceItIsEmpty() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY)
        val store = FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler))
        val kept = WatchTrailShelf(trails = listOf(watchTrail()))

        assertThat(store.write(kept)).isTrue()
        assertThat(FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler)).read())
            .isEqualTo(WatchTrailRead.Loaded(kept))

        assertThat(store.write(WatchTrailShelf())).isTrue()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
        assertThat(store.read()).isEqualTo(WatchTrailRead.Loaded(WatchTrailShelf()))
    }

    @Test
    fun anUnreadableFileReadsAsNoTrails() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY).apply { mkdirs() }
        File(directory, FileWatchTrailStore.FILE_NAME).writeText("not a shelf")

        assertThat(FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler)).read())
            .isEqualTo(WatchTrailRead.Loaded(WatchTrailShelf()))
    }

    @Test
    fun aFailedWritePreservesThePreviousFileAndCleansUpStagingBytes() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY)
        val ops = FaultyWatchTrailFileOps()
        val store = FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler), ops)
        val first = WatchTrailShelf(trails = listOf(watchTrail(hikeId = "hike-1", sentAt = 1_000L)))
        val second = WatchTrailShelf(trails = listOf(watchTrail(hikeId = "hike-2", sentAt = 2_000L)))
        assertThat(store.write(first)).isTrue()

        ops.failWrite = true
        assertThat(store.write(second)).isFalse()

        ops.failWrite = false
        assertThat(store.read()).isEqualTo(WatchTrailRead.Loaded(first))
        assertThat(directory.listFiles().orEmpty().map(File::getName)).containsExactly(FileWatchTrailStore.FILE_NAME)
    }

    @Test
    fun aFailedReplacementPreservesThePreviousFileAndCleansUpStagingBytes() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY)
        val ops = FaultyWatchTrailFileOps()
        val store = FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler), ops)
        val first = WatchTrailShelf(trails = listOf(watchTrail(hikeId = "hike-1", sentAt = 1_000L)))
        val second = WatchTrailShelf(trails = listOf(watchTrail(hikeId = "hike-2", sentAt = 2_000L)))
        assertThat(store.write(first)).isTrue()

        ops.failReplace = true
        assertThat(store.write(second)).isFalse()

        ops.failReplace = false
        assertThat(store.read()).isEqualTo(WatchTrailRead.Loaded(first))
        assertThat(directory.listFiles().orEmpty().map(File::getName)).containsExactly(FileWatchTrailStore.FILE_NAME)
    }

    @Test
    fun aFailedDeleteReportsFailureAndKeepsThePreviousFile() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY)
        val ops = FaultyWatchTrailFileOps()
        val store = FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler), ops)
        val kept = WatchTrailShelf(trails = listOf(watchTrail()))
        assertThat(store.write(kept)).isTrue()

        ops.failDelete = true
        assertThat(store.write(WatchTrailShelf())).isFalse()

        ops.failDelete = false
        assertThat(store.read()).isEqualTo(WatchTrailRead.Loaded(kept))
    }

    @Test
    fun aFailedSyncAfterTheReplacementOrDeleteIsNotReportedAsDurable() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY)
        val ops = FaultyWatchTrailFileOps()
        val store = FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler), ops)
        val kept = WatchTrailShelf(trails = listOf(watchTrail()))

        ops.failSync = true
        assertThat(store.write(kept)).isFalse()
        assertThat(directory.listFiles().orEmpty().map(File::getName)).containsExactly(FileWatchTrailStore.FILE_NAME)
        ops.failSync = false
        assertThat(store.write(kept)).isTrue()

        ops.failSync = true
        assertThat(store.write(WatchTrailShelf())).isFalse()
        assertThat(directory.listFiles().orEmpty().map(File::getName))
            .doesNotContain("${FileWatchTrailStore.FILE_NAME}.tmp")
    }

    @Test
    fun aShelfThatCannotBeLookedUpIsAFailedReadNotAnEmptyShelf() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY)
        val store = FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler))
        val kept = WatchTrailShelf(trails = listOf(watchTrail()))
        assertThat(store.write(kept)).isTrue()

        // Without search permission on the directory, File.exists() answers false for the shelf.
        assertThat(directory.setExecutable(false, false)).isTrue()
        try {
            assumeFalse(File(directory, FileWatchTrailStore.FILE_NAME).exists())
            assertThat(store.read()).isEqualTo(WatchTrailRead.Failed)
        } finally {
            directory.setExecutable(true, false)
        }
        assertThat(store.read()).isEqualTo(WatchTrailRead.Loaded(kept))
    }

    @Test
    fun aTemporaryReadFailureDoesNotReadAsAnEmptyShelf() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY)
        val ops = FaultyWatchTrailFileOps()
        val store = FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler), ops)
        val kept = WatchTrailShelf(trails = listOf(watchTrail()))
        assertThat(store.write(kept)).isTrue()

        ops.failRead = true
        assertThat(store.read()).isEqualTo(WatchTrailRead.Failed)

        ops.failRead = false
        assertThat(store.read()).isEqualTo(WatchTrailRead.Loaded(kept))
    }
}
