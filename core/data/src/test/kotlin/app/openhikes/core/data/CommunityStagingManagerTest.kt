package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CommunityStagingManagerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.cacheDir, CommunityStagingManager.STAGING_DIR_NAME)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun aFolderIsInUseFromTheMomentItIsHandedOutUntilItIsDeleted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val manager = CommunityStagingManager(context, TestClock(), dispatcher)
        val leftBehind = File(root, "preview_earlier").apply { mkdirs() }
        assertThat(manager.isInUse(leftBehind)).isFalse()

        // A preview's folder is made by its first download, and is in use before that.
        val preview = manager.newVisitDirectoryPath("preview")
        val area = manager.createVisitDirectory("area")
        assertThat(preview.exists()).isFalse()
        assertThat(manager.isInUse(preview)).isTrue()
        assertThat(manager.isInUse(area)).isTrue()

        manager.deleteDirectory(preview)
        manager.deleteVisitDirectories("area", keep = emptySet())
        assertThat(manager.isInUse(preview)).isFalse()
        assertThat(manager.isInUse(area)).isFalse()
        assertThat(area.exists()).isFalse()
    }
}
