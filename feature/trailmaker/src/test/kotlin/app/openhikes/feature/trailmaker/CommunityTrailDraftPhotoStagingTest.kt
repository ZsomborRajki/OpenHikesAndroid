package app.openhikes.feature.trailmaker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityTrailDraftPhotoStagingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.cacheDir, CommunityStagingManager.STAGING_DIR_NAME)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun aDrawingsPhotosLeftByAKilledProcessGoAtTheNextLaunchAndThisProcesssStayUntilDiscarded() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        scope.runTest {
            val leftBehind = CommunityTrailDraftPhotoStaging(
                CommunityStagingManager(context, dispatcher),
                backgroundScope,
                dispatcher
            ).createDirectory().apply { File(this, "area-1.jpg").writeText("x") }
            val manager = CommunityStagingManager(context, dispatcher)
            val staging = CommunityTrailDraftPhotoStaging(manager, backgroundScope, dispatcher)
            val first = staging.createDirectory()

            manager.sweepAbandoned()
            assertThat(leftBehind.exists()).isFalse()
            assertThat(first.exists()).isTrue()

            // A second drawing in the same process leaves the first one's photos alone.
            val second = staging.createDirectory()
            assertThat(first.exists()).isTrue()
            assertThat(second.exists()).isTrue()

            staging.discard(first, pending = null, save = null)
            runCurrent()
            assertThat(first.exists()).isFalse()
            assertThat(second.exists()).isTrue()
        }
    }

    @Test
    fun aSaveStillCopyingADrawingsPhotosFinishesBeforeTheyGo() {
        val dispatcher = StandardTestDispatcher()
        TestScope(dispatcher).runTest {
            val manager = CommunityStagingManager(context, dispatcher)
            val staging = CommunityTrailDraftPhotoStaging(manager, backgroundScope, dispatcher)
            val directory = staging.createDirectory()
            val save = Job()

            staging.discard(directory, pending = null, save = save)
            runCurrent()
            assertThat(save.isActive).isTrue()
            assertThat(directory.exists()).isTrue()

            save.complete()
            runCurrent()
            assertThat(directory.exists()).isFalse()
        }
    }
}
