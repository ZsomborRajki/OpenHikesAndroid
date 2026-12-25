package app.openhikes.feature.trailmaker

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteElevationSummary
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The head of Trail Maker's route card shows its figures as arrows and numbers. TalkBack hears one
 * stop instead, a heading, that says each figure once and in words.
 */
@RunWith(RobolectricTestRunner::class)
class TrailMakerRouteHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var hostView: View

    private fun show(elevation: RouteElevationSummary? = null, isMeasuring: Boolean = false) {
        composeRule.setContent {
            hostView = LocalView.current
            OpenHikesTheme(dynamicColor = false) {
                RouteHeaderRow(
                    distanceMeters = 5_200.0,
                    travelTimeSeconds = 4_800.0,
                    elevationSummary = elevation,
                    isMeasuringElevation = isMeasuring,
                    distanceUnit = DistanceUnit.METRIC
                )
            }
        }
    }

    /** The header's one node; what it merges is in its own semantics. */
    private fun header(): SemanticsNodeInteraction = composeRule.onRoot().onChild()

    @Test
    fun saysTheClimbAndTheDescentInWordsAndEachFigureOnce() {
        show(elevation = CLIMB_AND_DESCENT)

        header()
            .assertTextEquals("Route")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
            // The figures change with every stop drawn: TalkBack must not read each change out.
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assert(
                hasStateDescription(
                    "5.2 kilometers, 1 hour 20 minutes, 340 meters of climb, 120 meters of descent"
                )
            )
        listOf(
            OpenHikesTestTags.TRAIL_DRAFT_CLIMB,
            OpenHikesTestTags.TRAIL_DRAFT_DESCENT,
            OpenHikesTestTags.TRAIL_DRAFT_LENGTH
        ).forEach { composeRule.onNodeWithTag(it, useUnmergedTree = true).assertIsDisplayed() }
    }

    @Test
    fun saysTheClimbIsBeingMeasuredAndNotAProgressBarOfNothing() {
        show(isMeasuring = true)

        header()
            .assertTextEquals("Route")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assert(hasStateDescription("5.2 kilometers, 1 hour 20 minutes, measuring the climb"))
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_ELEVATION_MEASURING, useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun saysTheLengthAndTheTimeAloneWhereNoHeightIsKnown() {
        show()

        header()
            .assertTextEquals("Route")
            .assert(hasStateDescription("5.2 kilometers, 1 hour 20 minutes"))
    }

    /**
     * Android takes a heading from the node TalkBack stops on, not from what that node merges, so
     * this reads what the platform is handed: a merged heading would pass on the semantics alone.
     */
    @Test
    fun theStopItselfIsTheHeading() {
        show(elevation = CLIMB_AND_DESCENT)

        val stop = accessibilityNodeInfo(header())

        assertThat(stop.isScreenReaderFocusable).isTrue()
        assertThat(stop.isHeading).isTrue()
        assertThat(stop.stateDescription.toString()).contains("340 meters of climb, 120 meters of descent")
    }

    /** What the platform hands TalkBack for [node]. */
    private fun accessibilityNodeInfo(node: SemanticsNodeInteraction): AccessibilityNodeInfo {
        val id = node.fetchSemanticsNode().id
        return composeRule.runOnIdle {
            requireNotNull(hostView.accessibilityNodeProvider?.createAccessibilityNodeInfo(id)) {
                "No accessibility node for the route header"
            }
        }
    }

    private companion object {
        val CLIMB_AND_DESCENT = RouteElevationSummary(
            lowMeters = 470.0,
            highMeters = 810.0,
            gainMeters = 340.0,
            lossMeters = 120.0
        )
    }
}
