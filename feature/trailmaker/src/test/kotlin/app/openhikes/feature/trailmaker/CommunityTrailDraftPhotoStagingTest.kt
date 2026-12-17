package app.openhikes.feature.trailmaker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    fun aDrawingsPhotosLeftByAKilledProcessGoWhenTheNextDrawingStagesItsOwn() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        scope.runTest {
            val manager = CommunityStagingManager(context, TestClock(), dispatcher)
            val leftBehind = manager.createVisitDirectory("maker").apply { File(this, "area-1.jpg").writeText("x") }
            val community = manager.createVisitDirectory("visit")
            val staging = CommunityTrailDraftPhotoStaging(manager, backgroundScope, dispatcher)

            val first = staging.createDirectory()
            assertThat(leftBehind.exists()).isFalse()
            assertThat(community.exists()).isTrue()

            // A second drawing in the same process leaves the first one's photos alone.
            val second = staging.createDirectory()
            assertThat(first.exists()).isTrue()
            assertThat(second.exists()).isTrue()

            staging.discard(first, pending = null)
            runCurrent()
            assertThat(first.exists()).isFalse()
            assertThat(second.exists()).isTrue()
        }
    }
}
