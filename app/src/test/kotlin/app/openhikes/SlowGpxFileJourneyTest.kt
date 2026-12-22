package app.openhikes

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A GPX file opened from a cloud app that never delivers it: the hiker sees that it is being read,
 * stops it, and the file opened after it takes the map at once, though the cloud app takes no
 * notice of the stop and still holds the thread that asked it.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SlowGpxFileJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    /** Never let go while a test runs: only so that no thread outlives it. */
    private val testIsOver = CountDownLatch(1)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = testIsOver.countDown()

    @Test
    fun aFileThatNeverArrivesCanBeStoppedAndTheNextOneOpens() {
        ActivityScenario.launch<MainActivity>(libraryIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), JOURNEY_WAIT_MILLIS)
            val asked = CountDownLatch(1)
            var signal: CancellationSignal? = null
            val stuck = serveDocument(CLOUD_URI) {
                signal = it
                asked.countDown()
                testIsOver.await()
                TestFixtures.thumseeThreeDaysGpxBytes()
            }
            val good = serveDocument(FILES_URI) { TestFixtures.thumseeLoopFastGpxBytes() }

            scenario.deliverNewIntentKeepingLaunchIntent(openWith(stuck))
            scenario.deliverNewIntentKeepingLaunchIntent(openWith(good))
            composeRule.waitUntilMainLooperShows { asked.count == 0L }
            // Not at once, or every file would flash the notice.
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_NOTICE).assertDoesNotExist()
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            composeRule.onNodeWithText("Importing GPX…").assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_STOP).performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_NOTICE).assertDoesNotExist()
            composeRule.waitUntilMainLooperShows { signal?.isCanceled == true }
            val titles = runBlocking { hikeRepository.hikes.first().map { it.displayTitle } }
            assertThat(titles).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        }
    }

    private fun openWith(uri: Uri): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/gpx+xml")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .setClassName(context, MainActivity::class.java.name)

    private fun libraryIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
    }

    private companion object {
        const val CLOUD_URI = "content://com.example.cloud.documents/document/7"
        const val FILES_URI = "content://com.android.externalstorage.documents/document/primary%3AThumsee.gpx"
    }
}
