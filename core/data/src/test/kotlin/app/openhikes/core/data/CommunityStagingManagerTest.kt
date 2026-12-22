package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CommunityStagingManagerTest {
    @get:Rule
    val outside = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.cacheDir, CommunityStagingManager.STAGING_DIR_NAME)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun aFolderIsInUseFromTheMomentItIsHandedOutUntilItIsDeleted() = runTest {
        val manager = aProcess()
        val leftBehind = File(root, "preview_earlier").apply { mkdirs() }
        assertThat(manager.isInUse(leftBehind)).isFalse()

        // A preview's folder is made by its first download, and is in use before that.
        val preview = manager.newVisitDirectoryPath("preview")
        val area = manager.createVisitDirectory("area")
        assertThat(preview.exists()).isFalse()
        assertThat(manager.isInUse(preview)).isTrue()
        assertThat(manager.isInUse(area)).isTrue()

        manager.deleteDirectory(preview)
        manager.deleteDirectory(area)
        assertThat(manager.isInUse(preview)).isFalse()
        assertThat(manager.isInUse(area)).isFalse()
        assertThat(area.exists()).isFalse()
    }

    @Test
    fun aFolderGivenBackGoesEvenIfTheCallerIsCancelledBeforeItsTurn() = runTest {
        val manager = aProcess()
        val folder = manager.createVisitDirectory("area").withPhoto()
        val other = manager.createVisitDirectory("area").withPhoto()
        val caller = launch(start = CoroutineStart.UNDISPATCHED) { manager.deleteDirectory(folder) }

        caller.cancel()
        assertThat(folder.exists()).isTrue()
        advanceUntilIdle()

        assertThat(folder.exists()).isFalse()
        assertThat(manager.isInUse(folder)).isFalse()
        assertThat(other.list()).asList().containsExactly(PHOTO)
    }

    /** The clock can be changed and the phone restarted between two processes, so no date counts. */
    @Test
    fun aSweepDeletesAnEarlierProcesssFoldersAndNeverOneInUseWhateverTheirDates() = runTest {
        val earlier = aProcess()
        val dates = listOf(LONG_AGO_MILLIS, LATELY_MILLIS, FAR_AHEAD_MILLIS)
        val leftBehind = listOf("area", "preview", "maker").zip(dates) { prefix, date ->
            earlier.createVisitDirectory(prefix).withPhoto().dated(date)
        }
        val manager = aProcess()
        val inUse = dates.map { date -> manager.createVisitDirectory("preview").withPhoto().dated(date) }

        manager.sweepAbandoned()

        assertThat(leftBehind.filter(File::exists)).isEmpty()
        for (folder in inUse) assertThat(folder.list()).asList().containsExactly(PHOTO)
    }

    @Test
    fun aProcessSweepsOnceAndLeavesAFolderItCouldNotDeleteToTheNext() = runTest {
        val stuck = aProcess().createVisitDirectory("area").withPhoto()
        val other = aProcess().createVisitDirectory("preview").withPhoto()
        val manager = aProcess()
        stuck.setWritable(false)
        try {
            manager.sweepAbandoned()
            assertThat(stuck.list()).asList().containsExactly(PHOTO)
            assertThat(other.exists()).isFalse()
        } finally {
            stuck.setWritable(true)
        }

        // A second window of the same process asks again.
        manager.sweepAbandoned()
        assertThat(stuck.exists()).isTrue()

        aProcess().sweepAbandoned()
        assertThat(stuck.exists()).isFalse()
    }

    @Test
    fun aSweepRemovesLinksWithoutFollowingThemOutOfTheCache() = runTest {
        val kept = outside.newFolder("hikes").withPhoto()
        val leftBehind = aProcess().createVisitDirectory("area")
        val links = listOf(File(root, "preview_link"), File(leftBehind, "link"))
        for (link in links) Files.createSymbolicLink(link.toPath(), kept.toPath())

        aProcess().sweepAbandoned()

        assertThat(root.list()).isEmpty()
        assertThat(kept.list()).asList().containsExactly(PHOTO)
    }

    /** What a process knows of its folders ends with it, and each has one manager. */
    private fun TestScope.aProcess() = CommunityStagingManager(context, StandardTestDispatcher(testScheduler))

    private fun File.withPhoto(): File = apply { File(this, PHOTO).writeText("x") }

    private fun File.dated(epochMillis: Long): File = apply { check(setLastModified(epochMillis)) }

    private companion object {
        const val PHOTO = "commons_9001.jpg"
        const val LONG_AGO_MILLIS = 1_000_000_000_000L
        const val LATELY_MILLIS = 1_790_000_000_000L
        const val FAR_AHEAD_MILLIS = 4_000_000_000_000L
    }
}
