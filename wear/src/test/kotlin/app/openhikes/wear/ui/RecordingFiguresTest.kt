package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.record.WatchRecordingFixtures
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The climb and the average speed on the recording screen, as they are drawn and as TalkBack reads them. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class RecordingFiguresTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var shown by mutableStateOf(WatchRecordingFixtures.active())
    private var unit by mutableStateOf(DistanceUnit.METRIC)

    private fun showScreen() = composeRule.setContent {
        OpenHikesWatchTheme(useDynamicColor = false) {
            AppScaffold {
                WatchRecordingScreen(
                    state = shown,
                    distanceUnit = unit,
                    waiting = WaitingWalks(isLoaded = true),
                    needsPermission = false,
                    actions = WatchRecordingActions(),
                    nowEpochMillis = { WatchRecordingFixtures.START_MILLIS }
                )
            }
        }
    }

    @Test
    fun eachFigureIsReadOnceWithItsNameAndUnitInTheHikersUnit() {
        shown = WatchRecordingFixtures.active(climbMeters = 342.0, averageSpeedMps = 1.4)
        showScreen()

        assertFigure(WatchTestTags.RECORD_CLIMB, listOf("Climb", "342\u00A0m"), "Climb 342 meters")
        assertFigure(
            WatchTestTags.RECORD_AVERAGE_SPEED,
            listOf("Avg speed", "5.0\u00A0km/h"),
            "Average speed 5.0 kilometers per hour"
        )

        unit = DistanceUnit.IMPERIAL
        assertFigure(WatchTestTags.RECORD_CLIMB, listOf("Climb", "1,122\u00A0ft"), "Climb 1,122 feet")
        assertFigure(
            WatchTestTags.RECORD_AVERAGE_SPEED,
            listOf("Avg speed", "3.1\u00A0mph"),
            "Average speed 3.1 miles per hour"
        )
    }

    @Test
    fun aFigureTheWatchCannotSayIsADashAndNeverZero() {
        shown = WatchRecordingFixtures.active(climbMeters = null, averageSpeedMps = null)
        showScreen()

        assertFigure(WatchTestTags.RECORD_CLIMB, listOf("Climb", "—"), "Climb Not available")
        assertFigure(WatchTestTags.RECORD_AVERAGE_SPEED, listOf("Avg speed", "—"), "Average speed Not available")

        // A level hike whose heights are known did climb nothing.
        shown = WatchRecordingFixtures.active(climbMeters = 0.0)
        assertFigure(WatchTestTags.RECORD_CLIMB, listOf("Climb", "0\u00A0m"), "Climb 0 meters")
    }

    /** The figure as drawn, name over value, and as the one thing TalkBack reads. */
    private fun assertFigure(tag: String, drawn: List<String>, spoken: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
        composeRule.onNodeWithTag(tag)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, drawn.map(::AnnotatedString)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(spoken)))
    }
}
