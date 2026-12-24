package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.Hyphens
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchTrail
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every place the watch draws a trail's or a hike's name draws it unhyphenated and whole, on a
 * small round watch where a long word fills a line: the trail rows and the followed trail on the
 * home screen, the trail's and the follow's headings, and the trail line under the phone's hike
 * and the watch's own.
 */
// Native graphics lays the text out with real glyphs, as the watch does.
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class TrailNameStyleTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theHomeScreensRowsDrawTheNameUnhyphenated() {
        show {
            WatchHomeScreen(
                watch = WatchRecordingState.Idle(),
                distanceUnit = DistanceUnit.METRIC,
                waitingCount = 0,
                phone = WatchPhoneRecordingDisplay.NotRecording,
                trails = listOf(trail),
                following = following,
                onOpenRecord = {},
                onOpenPhone = {},
                onOpenFollow = {},
                onOpenTrail = {}
            )
        }
        // The followed trail's row, first, and the trail's own row, further down.
        for (row in listOf(WatchTestTags.FOLLOWING, WatchTestTags.trailRow(trail.hikeId))) {
            composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(row))
            val name = composeRule.onNode(hasText(NAME) and hasAnyAncestor(hasTestTag(row)), useUnmergedTree = true)
            assertWithMessage(row).that(layoutOf(name).layoutInput.style.hyphens).isEqualTo(Hyphens.None)
        }
    }

    @Test
    fun aTrailsHeadingIsTheWholeNameUnhyphenated() {
        show {
            TrailDetailScreen(
                trail = trail,
                distanceUnit = DistanceUnit.METRIC,
                isFollowing = false,
                needsPermission = false,
                serviceRefused = false,
                onFollow = {},
                onOpenFollow = {},
                onOpenMap = {},
                onRemove = {}
            )
        }

        assertWholeHeading()
    }

    @Test
    fun theFollowsHeadingIsTheWholeNameUnhyphenated() {
        show {
            TrailFollowScreen(
                state = following,
                position = remember { mutableStateOf(null) },
                elapsedRealtimeMillis = { 0L },
                distanceUnit = DistanceUnit.METRIC,
                onOpenMap = {},
                onStop = {},
                onDismissCue = {}
            )
        }

        assertWholeHeading()
    }

    @Test
    fun thePhonesHikeNamesItsTrailUnhyphenated() {
        val state = WatchPhoneLinkState().received(
            WatchPhoneRecording(
                state = WatchPhoneRecordingState.RECORDING,
                elapsedSeconds = 754.0,
                distanceMeters = 2_414.0,
                distanceUnit = DistanceUnit.METRIC,
                trailName = NAME,
                updatedAtEpochMillis = 1L
            ),
            atMonotonicMillis = 0L
        )
        show {
            PhoneRecordingScreen(
                state = state,
                distanceUnit = DistanceUnit.METRIC,
                onPress = { _, _ -> },
                onAcknowledgeRefusal = {},
                nowMonotonicMillis = { 0L }
            )
        }

        assertUnhyphenatedTrailLine()
    }

    @Test
    fun theWatchsOwnHikeNamesItsTrailUnhyphenated() {
        show {
            WatchRecordingScreen(
                state = WatchRecordingFixtures.active(distanceMeters = 2_414.0, trailName = NAME),
                distanceUnit = DistanceUnit.METRIC,
                waiting = WaitingWalks(isLoaded = true),
                needsPermission = false,
                actions = WatchRecordingActions(),
                nowEpochMillis = { WatchRecordingFixtures.START_MILLIS }
            )
        }

        assertUnhyphenatedTrailLine()
    }

    private fun show(screen: @Composable () -> Unit) {
        composeRule.setContent { OpenHikesWatchTheme(useDynamicColor = false) { AppScaffold { screen() } } }
    }

    /** The heading holds the whole name, broken only where its lines run out, and reads as a heading. */
    private fun assertWholeHeading() {
        val heading = composeRule.onNodeWithText(NAME, useUnmergedTree = true)
        val layout = layoutOf(heading)
        assertThat(layout.layoutInput.style.hyphens).isEqualTo(Hyphens.None)
        // The long word takes a line of its own at least, so the name wraps.
        assertThat(layout.lineCount).isAtLeast(2)
        assertThat(layout.getLineEnd(layout.lineCount - 1)).isEqualTo(NAME.length)
        assertThat(layout.isLineEllipsized(layout.lineCount - 1)).isFalse()
        composeRule.onNodeWithText(NAME).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    /** The trail line under a hike's figures, below the fold: unhyphenated, and its text the whole name. */
    private fun assertUnhyphenatedTrailLine() {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(NAME))
        val line = composeRule.onNodeWithText(NAME, useUnmergedTree = true)
        assertWithMessage("TalkBack reads the text, which is the whole name")
            .that(line.fetchSemanticsNode().config[SemanticsProperties.Text].single().text)
            .isEqualTo(NAME)
        assertThat(layoutOf(line).layoutInput.style.hyphens).isEqualTo(Hyphens.None)
    }

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private companion object {
        /** Hyphens of its own, and a word the width of a small watch's heading. */
        const val NAME = "Hans-Ertl-Weg zum Wanderparkplatzzufahrt"

        val trail = WatchTrail(
            hikeId = "hike-1",
            title = NAME,
            points = listOf(GeoCoordinate(47.0, 12.0), GeoCoordinate(47.01, 12.0)),
            pauseIndices = emptyList(),
            junctions = emptyList(),
            lengthMeters = 4_828.0,
            toleranceMeters = 2.0,
            sentAtEpochMillis = 1L,
            distanceUnit = DistanceUnit.METRIC
        )

        val following = TrailFollowState(
            hikeId = "hike-2",
            title = NAME,
            reading = WatchFollowReading(
                isOnTrail = true,
                coveredFraction = 0.25,
                metersLeft = 3_600.0,
                nextJunction = null,
                hasReachedEnd = false
            ),
            cue = null
        )
    }
}
