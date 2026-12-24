package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Where the follow screen's rows are as the next turn and a junction warning come and go among them. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch")
class TrailFollowRowsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var cue by mutableStateOf<ShownJunctionCue?>(null)
    private val position = mutableStateOf<WatchFollowPosition?>(hiker(secondsAgo = 0))

    private fun hiker(secondsAgo: Int) = WatchFollowPosition(
        coordinate = GeoCoordinate(47.0, 12.0),
        courseDegrees = null,
        fixEpochMillis = 0L,
        takenAtMillis = NOW - secondsAgo * 1_000L,
        nearestOnTrail = GeoCoordinate(47.0, 12.0),
        offTrailMeters = 0.0
    )

    private fun show() {
        val reading = WatchFollowReading(
            isOnTrail = true,
            coveredFraction = 0.25,
            metersLeft = 3_600.0,
            nextJunction = WatchJunctionAhead(JunctionManeuver.KEEP_LEFT, 140.0),
            hasReachedEnd = false
        )
        composeRule.setContent {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold {
                    TrailFollowScreen(
                        state = TrailFollowState("hike-1", TITLE, reading, cue),
                        position = position,
                        elapsedRealtimeMillis = { NOW },
                        distanceUnit = DistanceUnit.METRIC,
                        onOpenMap = {},
                        onStop = {},
                        onDismissCue = {}
                    )
                }
            }
        }
    }

    /** Scrolls until [row] is the first one below the time. */
    private fun scrollToRow(row: Int) {
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(row)
        composeRule.waitForIdle()
    }

    private fun topOf(tag: String): Dp = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    private fun warn() {
        cue = ShownJunctionCue(7, JunctionCue(0, JunctionManeuver.TURN_RIGHT, metersAhead = 40.0))
        composeRule.waitForIdle()
    }

    private fun assertWarningIsSeen() {
        composeRule.onNodeWithTag(WatchTestTags.JUNCTION_CUE).assertIsDisplayed()
        assertThat(topOf(WatchTestTags.JUNCTION_CUE)).isAtLeast(0.dp)
    }

    /** The signal goes and comes back while the hiker is about to tap a button further down. */
    @Test
    fun theButtonsInViewStayPutAsTheNextTurnGoesAndComesBack() {
        show()
        scrollToRow(MAP_ROW)
        val top = topOf(WatchTestTags.OPEN_MAP)

        position.value = hiker(secondsAgo = 60)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WatchTestTags.NEXT_JUNCTION).assertDoesNotExist()
        assertThat(topOf(WatchTestTags.OPEN_MAP)).isEqualTo(top)

        position.value = hiker(secondsAgo = 0)
        composeRule.waitForIdle()
        assertThat(topOf(WatchTestTags.OPEN_MAP)).isEqualTo(top)
    }

    @Test
    fun aWarningIsSeenWithTheListAtItsTopWhichStaysThere() {
        show()
        val title = composeRule.onNodeWithText(TITLE)
        val titleTop = title.getUnclippedBoundsInRoot().top
        val statusTop = topOf(WatchTestTags.FOLLOW_STATUS)

        warn()
        assertWarningIsSeen()
        assertThat(title.getUnclippedBoundsInRoot().top).isEqualTo(titleTop)

        cue = null
        composeRule.waitForIdle()
        assertThat(title.getUnclippedBoundsInRoot().top).isEqualTo(titleTop)
        assertThat(topOf(WatchTestTags.FOLLOW_STATUS)).isEqualTo(statusTop)
    }

    /** Down by the title, to have the buttons in view. */
    @Test
    fun aWarningIsSeenWithTheListALittleWayDown() {
        show()
        scrollToRow(STATUS_ROW)

        warn()

        assertWarningIsSeen()
    }

    /** TalkBack says a live region again when it is another one. */
    @Test
    fun theStatusIsTheSameOneAsAWarningComesAndGoes() {
        show()
        fun statusId() = composeRule.onNodeWithTag(WatchTestTags.FOLLOW_STATUS).fetchSemanticsNode().id
        val before = statusId()

        warn()
        assertThat(statusId()).isEqualTo(before)

        cue = null
        composeRule.waitForIdle()
        assertThat(statusId()).isEqualTo(before)
    }

    private companion object {
        const val NOW = 5_000_000L
        const val TITLE = "Thumsee Loop"
        const val STATUS_ROW = 1

        /** With a turn ahead: the title, the status, what is left and walked, and the turn come first. */
        const val MAP_ROW = 5
    }
}
