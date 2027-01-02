package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.textLayout
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.R as HikesR
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The lowered sheet grows with the text, so the line under *My Hikes* is whole at every text size. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LoweredSheetTextSizeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun atTheNormalTextSizeTheLoweredSheetKeepsItsHeight() = onLoweredSheet {
        assertThat(sheetHeight().value).isWithin(PIXEL).of(NORMAL_HEIGHT.value)
        assertSavedHikesLineIsWhole()
    }

    @Test
    @Config(fontScale = 0.85f)
    fun smallerTextLeavesTheButtonsOfAHeaderTheirRoom() = onLoweredSheet {
        assertThat(sheetHeight().value).isWithin(PIXEL).of(NORMAL_HEIGHT.value)
    }

    @Test
    @Config(fontScale = 1.5f)
    fun atOneAndAHalfTheTextSizeTheSavedHikesLineIsWhole() = onLoweredSheet { assertSavedHikesLineIsWhole() }

    @Test
    @Config(fontScale = 2f)
    fun atDoubleTextSizeTheLineIsWholeAndWhatStandsOnTheSheetRisesWithIt() = onLoweredSheet {
        assertSavedHikesLineIsWhole()
        assertTheMapStandsClearOfTheSheet()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port", fontScale = 2f)
    fun onASmallPhoneAtDoubleTextSizeHalfHeightIsStillHigherThanLowered() = onLoweredSheet {
        assertSavedHikesLineIsWhole()
        assertTheMapStandsClearOfTheSheet()
        val lowered = sheetHeight()

        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
        composeRule.waitForIdle()

        assertThat(sheetHeight()).isGreaterThan(lowered + CLEAR_STEP)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-port", fontScale = 2f)
    fun aSavedHikesLineTooLongForItsRoomEndsInAnEllipsisUntilTheSheetIsRaised() = onLoweredSheet {
        assertSavedHikesLineIsWhole()
        val lowered = composeRule.onNodeWithText(savedHikes).textLayout()
        assertThat(lowered.isLineEllipsized(0)).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
        composeRule.waitForIdle()

        val raised = composeRule.onNodeWithText(savedHikes).textLayout()
        assertThat(raised.lineCount).isEqualTo(2)
        assertThat(raised.isLineEllipsized(1)).isFalse()
    }

    private fun onLoweredSheet(check: () -> Unit) {
        ActivityScenario.launch<MainActivity>(homeWithOneHike()).use {
            composeRule.waitUntilExactlyOneExists(hasText(savedHikes), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WEATHER_CHIP), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            check()
        }
    }

    private fun assertSavedHikesLineIsWhole() {
        val line = composeRule.onNodeWithText(savedHikes)
        // A line that does not fit is cut to the room there is, so its bounds alone would look right.
        val layout = line.textLayout()
        assertThat(layout.getLineBottom(layout.lineCount - 1)).isAtMost(layout.size.height + 1f)
        assertThat(line.getUnclippedBoundsInRoot().bottom).isAtMost(windowBottom())
    }

    private fun assertTheMapStandsClearOfTheSheet() {
        val sheetTop = sheet().getUnclippedBoundsInRoot().top
        for (tag in listOf(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON, OpenHikesTestTags.MAP_ATTRIBUTION)) {
            assertThat(composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().bottom).isLessThan(sheetTop)
        }
        val viewport = checkNotNull((trailMapRenderer as FakeTrailMapRenderer).lastViewportPadding.value)
        assertThat(viewport.calculateBottomPadding().value).isWithin(PIXEL).of(sheetHeight().value)
    }

    private val savedHikes: String
        get() = context.resources.getQuantityString(HikesR.plurals.hikes_library_count, 1, 1)

    private fun sheet(): SemanticsNodeInteraction = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET)

    /** What shows of the sheet, which is laid out at its full height and slid down. */
    private fun sheetHeight(): Dp = windowBottom() - sheet().getUnclippedBoundsInRoot().top

    private fun windowBottom(): Dp = composeRule.onRoot().getUnclippedBoundsInRoot().bottom

    private fun homeWithOneHike() = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "false")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_WEATHER, WeatherLaunchScenarios.SEEDED)
        putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
    }

    private companion object {
        const val PIXEL = 1f
        val NORMAL_HEIGHT = 112.dp
        val CLEAR_STEP = 40.dp
    }
}
