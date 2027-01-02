package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.R as HikesR
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a lowered sheet has no room for, because of large text or of long words on a narrow phone: never
 * half in sight there, and a hike can still be started, paused and resumed.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LoweredSheetHeaderRowsJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun atTheNormalTextSizeTheWholeButtonStandsBesideTheName() = onAHike {
        lowerTheSheet()

        assertWholeAboveTheEdge(OpenHikesTestTags.WALK_TOGGLE)
        assertWholeAboveTheEdge(OpenHikesTestTags.WEATHER_CHIP)
        assertLeftOut(OpenHikesTestTags.WALK_TOGGLE_LOWERED)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-port")
    fun longWordsAtTheNormalTextSizeLeaveTheLoweredSheetTheSmallButton() = walkFromTheLoweredSheet()

    /** The Italian button is so wide that it goes under the weather, and both stay beside the name. */
    @Test
    @Config(qualifiers = "it-w360dp-h800dp-port")
    fun aButtonOnALineOfItsOwnBesideTheNameLeavesTheLoweredSheetTheSmallOne() = walkFromTheLoweredSheet()

    @Test
    @Config(fontScale = 1.5f)
    fun atOneAndAHalfTheTextSizeAHikeIsStartedPausedAndResumedFromTheLoweredSheet() = walkFromTheLoweredSheet()

    @Test
    @Config(fontScale = 2f)
    fun atDoubleTextSizeAHikeIsStartedPausedAndResumedFromTheLoweredSheet() = walkFromTheLoweredSheet()

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-port", fontScale = 2f)
    fun onASmallPhoneWithLongWordsAHikeIsStartedPausedAndResumedFromTheLoweredSheet() = walkFromTheLoweredSheet()

    @Test
    @Config(qualifiers = "w360dp-h640dp-port", fontScale = 2f)
    fun aRecordingsPointCountWaitsForTheSheetToRise() = onHome {
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        waitFor(OpenHikesTestTags.RECORDING_POINT_COUNT)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_POINT_COUNT).assertIsDisplayed()

        lowerTheSheet()

        assertLeftOut(OpenHikesTestTags.RECORDING_POINT_COUNT)
        assertLeftOut(OpenHikesTestTags.WEATHER_CHIP)
        assertWholeAboveTheEdge(OpenHikesTestTags.RECORDING_PHASE)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun atTheNormalTextSizeOnlyARecordingsMapActionsWaitForTheSheetToRise() = onHome {
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        waitFor(OpenHikesTestTags.RECORDING_POINT_COUNT)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).assertIsDisplayed()

        lowerTheSheet()

        assertLeftOut(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON)
        assertWholeAboveTheEdge(OpenHikesTestTags.RECORDING_POINT_COUNT)
        assertWholeAboveTheEdge(OpenHikesTestTags.RECORDING_PHASE)
    }

    private fun walkFromTheLoweredSheet() = onAHike {
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).assertIsDisplayed()
        assertLeftOut(OpenHikesTestTags.WALK_TOGGLE_LOWERED)

        lowerTheSheet()

        assertLeftOut(OpenHikesTestTags.WALK_TOGGLE)
        assertLeftOut(OpenHikesTestTags.WEATHER_CHIP)
        tapLoweredButton(HikesR.string.walk_action_start, TrailWalkPhase.FOLLOWING)
        tapLoweredButton(HikesR.string.walk_action_pause, TrailWalkPhase.PAUSED)
        tapLoweredButton(HikesR.string.walk_action_resume, TrailWalkPhase.FOLLOWING)
    }

    private fun tapLoweredButton(labelRes: Int, leadsTo: TrailWalkPhase) {
        assertWholeAboveTheEdge(OpenHikesTestTags.WALK_TOGGLE_LOWERED)
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE_LOWERED)
            .assertContentDescriptionEquals(context.getString(labelRes))
            .performClick()
        composeRule.waitUntilMainLooperShows { trailWalkController.sessionState.value.phase == leadsTo }
        composeRule.waitForIdle()
    }

    private fun assertWholeAboveTheEdge(tag: String) {
        val node = composeRule.onNodeWithTag(tag).assertIsDisplayed()
        assertThat(node.getUnclippedBoundsInRoot().bottom).isAtMost(windowBottom())
    }

    /**
     * Not placed at all, and so found by neither TalkBack nor a keyboard. Not being displayed would say
     * less: these windows have no system bar, which a row below the sheet's edge would run into.
     */
    private fun assertLeftOut(tag: String) {
        assertThat(composeRule.onNodeWithTag(tag).fetchSemanticsNode().layoutInfo.isPlaced).isFalse()
    }

    private fun lowerTheSheet() {
        // From half height the handle raises the sheet first, and lowers it from there.
        repeat(2) {
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitForIdle()
        }
        val sheetTop = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top
        assertThat(windowBottom() - sheetTop).isLessThan(LOWERED_AT_MOST)
    }

    private fun windowBottom(): Dp = composeRule.onRoot().getUnclippedBoundsInRoot().height

    private fun onAHike(check: () -> Unit) = onHome {
        composeRule.onNode(hasText(HIKE, substring = true)).performClick()
        waitFor(OpenHikesTestTags.WALK_TOGGLE)
        waitFor(OpenHikesTestTags.WEATHER_CHIP)
        check()
    }

    private fun onHome(check: () -> Unit) {
        ActivityScenario.launch<MainActivity>(homeWithOneHike()).use {
            composeRule.waitUntilExactlyOneExists(hasText(HIKE, substring = true), JOURNEY_WAIT_MILLIS)
            check()
        }
    }

    private fun waitFor(tag: String) = composeRule.waitUntilExactlyOneExists(hasTestTag(tag), JOURNEY_WAIT_MILLIS)

    private fun homeWithOneHike() = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
        putExtra(LaunchConfigReader.EXTRA_WEATHER, WeatherLaunchScenarios.SEEDED)
        putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
    }

    private companion object {
        const val HIKE = "Thumsee Loop"
        val LOWERED_AT_MOST = 160.dp
    }
}
