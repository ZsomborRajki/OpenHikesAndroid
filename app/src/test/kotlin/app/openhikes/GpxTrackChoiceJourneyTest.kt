package app.openhikes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import java.io.ByteArrayInputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A GPX file of three days picked with Import GPX asks which tracks to keep, becomes a hike for
 * each one kept, with the places along it, opens the first, and says what it imported and what it
 * left out.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class GpxTrackChoiceJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aThreeTrackFileKeepsTheTwoTracksTickedWithTheirPlaces() {
        ActivityScenario.launch<MainActivity>(libraryIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).performClick()
            scenario.pickDocument(registerFile(THREE_DAYS_URI, TestFixtures.thumseeThreeDaysGpxBytes()))

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_NOTE)
                .assertTextEquals("1 waypoint lies on none of these tracks and won’t be imported.")
            composeRule.onNodeWithTag(OpenHikesTestTags.gpxTrackOption(1)).performScrollTo().performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT)
                .assertTextEquals("Import 2 Hikes")
                .performClick()

            // Nothing else was chosen while the file was read, so the first kept hike takes the map.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(TestFixtures.THUMSEE_DAY_ONE_TITLE),
                WAIT_MILLIS
            )
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.GPX_TRACK_CHOICE_SHEET), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_IMPORT_REPORT), WAIT_MILLIS)
            // The choice's note already said the off-track waypoint stays behind: said once, not twice.
            composeRule.onNode(
                hasText("Imported 2 of 3 tracks.") and hasAnyAncestor(hasTestTag(OpenHikesTestTags.HIKE_IMPORT_REPORT))
            ).assertExists()

            val placesByTitle = runBlocking {
                hikeRepository.hikes.first().associate { summary ->
                    summary.displayTitle to hikeRepository.observeHike(summary.id).first()?.places?.map { it.name }
                }
            }
            assertThat(placesByTitle).containsExactly(
                TestFixtures.THUMSEE_DAY_ONE_TITLE,
                listOf("Boathouse"),
                TestFixtures.THUMSEE_DAY_THREE_TITLE,
                listOf("Spring")
            )
        }
    }

    @Test
    fun cancellingTheTrackChoiceImportsNothing() {
        ActivityScenario.launch<MainActivity>(libraryIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).performClick()
            scenario.pickDocument(registerFile(THREE_DAYS_URI, TestFixtures.thumseeThreeDaysGpxBytes()))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.GPX_TRACK_CHOICE_CANCEL), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_CANCEL).performClick()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.GPX_TRACK_CHOICE_SHEET), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_REPORT).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_ERROR).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_EMPTY_STATE).assertExists()
            assertThat(runBlocking { hikeRepository.hikes.first() }).isEmpty()
        }
    }

    /** Answers the document picker Import GPX opened with [uri], the way the system does. */
    private fun ActivityScenario<MainActivity>.pickDocument(uri: Uri) {
        composeRule.waitForIdle()
        onActivity { activity ->
            val shadow = shadowOf(activity)
            val request = checkNotNull(shadow.nextStartedActivityForResult) { "Import GPX opened no picker" }
            assertThat(request.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
            shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private fun registerFile(uriString: String, bytes: ByteArray): Uri {
        val uri = Uri.parse(uriString)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        return uri
    }

    private fun libraryIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
    }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val THREE_DAYS_URI =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fthumsee-three-days.gpx"
    }
}
