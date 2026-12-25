package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a process knows of its sweep ends with it, so each [PhotoStagingManager] here is one process. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PhotoStagingManagerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aSweepDeletesWhatAnEarlierProcessStagedAndNothingElseInTheCache() = runTest {
        val leftBehind = aProcess().stageTwoOfEach()
        // Another app may still read a shared hike, a file picker may still be open over a GPX
        // snapshot, and a launch without its library shows the photos of its stand-in.
        val others = listOf(
            "shared_hikes/1-a/hike.zip",
            "gpx_save_snapshots/8127c27f-db07-4c63-ab8f-5370218a756e.gpx",
            "${LibraryHikePhotoStore.TEMPORARY_DIRECTORY_NAME}/photo.jpeg",
            "mirror-notes.txt",
            "photo.jpeg"
        ).map { path -> File(context.cacheDir, path).withBytes() }

        aProcess().sweepAbandoned()

        assertThat(leftBehind.filter(File::exists)).isEmpty()
        assertThat(others.filterNot(File::exists)).isEmpty()
    }

    /** An import, a save or a camera photo can be under way by the time the launch, or a second window, sweeps. */
    @Test
    fun whatThisProcessStagedOutlivesEverySweepItAsksFor() = runTest {
        val leftBehind = aProcess().stageTwoOfEach()
        val manager = aProcess()

        val underWay = manager.stageTwoOfEach()
        assertThat(leftBehind.filter(File::exists)).isEmpty()
        repeat(times = 2) { manager.sweepAbandoned() }

        assertThat(underWay.filterNot(File::exists)).isEmpty()
    }

    /** A path given out while the sweep still lists the cache could be swept with the rest. */
    @Test
    fun noPathIsGivenOutWhileTheSweepIsUnderWay() = runTest {
        val leftBehind = aProcess().stageTwoOfEach()
        val disk = BusyDisk(StandardTestDispatcher(testScheduler))
        val manager = aProcess(ioDispatcher = disk)
        val givenOut = mutableListOf<File>()

        disk.whileBusy {
            launch { manager.sweepAbandoned() }
            runCurrent()
            launch { givenOut += manager.newArchiveDirectoryPath() }
            launch { givenOut += manager.newArchiveSavePath() }
            launch { givenOut += manager.newGalleryCopyPath() }
            runCurrent()

            assertThat(givenOut).isEmpty()
            assertThat(leftBehind.filterNot(File::exists)).isEmpty()
        }
        runCurrent()

        assertThat(givenOut).hasSize(3)
        assertThat(leftBehind.filter(File::exists)).isEmpty()
    }

    /** A window closed as it opened takes its sweep with it, and the next import would find the leftovers. */
    @Test
    fun aSweepCancelledBeforeItsTurnIsLeftToTheNextToAsk() = runTest {
        val leftBehind = aProcess().stageTwoOfEach()
        val disk = BusyDisk(StandardTestDispatcher(testScheduler))
        val manager = aProcess(ioDispatcher = disk)
        disk.whileBusy {
            val closedWindow = launch { manager.sweepAbandoned() }
            runCurrent()
            closedWindow.cancel()
        }
        runCurrent()
        assertThat(leftBehind.filterNot(File::exists)).isEmpty()

        manager.newArchiveDirectoryPath()

        assertThat(leftBehind.filter(File::exists)).isEmpty()
    }

    private fun TestScope.aProcess(ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) =
        PhotoStagingManager(context, ioDispatcher)

    /** The files of two imports, two saves and two camera photos, as each of them writes its own. */
    private suspend fun PhotoStagingManager.stageTwoOfEach(): List<File> = List(2) {
        listOf(File(newArchiveDirectoryPath(), "photo-0"), newArchiveSavePath(), newGalleryCopyPath())
    }.flatten().map { it.withBytes() }

    private fun File.withBytes(): File = apply {
        checkNotNull(parentFile).mkdirs()
        writeText("x")
    }

    /** Holds what it is given only during [whileBusy], so that a failed check cannot leave a test waiting. */
    private class BusyDisk(private val disk: CoroutineDispatcher) : CoroutineDispatcher() {
        private val held = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        private var isBusy = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (isBusy) held.addLast(context to block) else disk.dispatch(context, block)
        }

        fun whileBusy(block: () -> Unit) {
            isBusy = true
            try {
                block()
            } finally {
                isBusy = false
                held.forEach { (context, work) -> disk.dispatch(context, work) }
                held.clear()
            }
        }
    }
}
