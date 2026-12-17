package app.openhikes.wear.trail

import app.openhikes.core.model.WatchTrailShelf
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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

        store.write(kept)
        assertThat(FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler)).read()).isEqualTo(kept)

        store.write(WatchTrailShelf())
        assertThat(directory.listFiles().orEmpty()).isEmpty()
        assertThat(store.read()).isEqualTo(WatchTrailShelf())
    }

    @Test
    fun anUnreadableFileReadsAsNoTrails() = runTest {
        val directory = File(folder.root, FileWatchTrailStore.DIRECTORY).apply { mkdirs() }
        File(directory, FileWatchTrailStore.FILE_NAME).writeText("not a shelf")

        assertThat(FileWatchTrailStore(directory, StandardTestDispatcher(testScheduler)).read())
            .isEqualTo(WatchTrailShelf())
    }
}
