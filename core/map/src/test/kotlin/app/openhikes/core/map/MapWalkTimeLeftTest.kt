package app.openhikes.core.map

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MapWalkTimeLeftTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun capsuleShowsTheShortFigureAndTalkBackHearsItInWordsWithoutALiveRegion() {
        var minutes by mutableIntStateOf(85)
        composeRule.setContent {
            OpenHikesTheme { WalkTimeLeftBubble(minutesLeft = minutes) }
        }

        bubble().assert(hasText("1h 25m left"))
        bubble().assertContentDescriptionEquals("1 hour 25 minutes left")
        bubble().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        minutes = 1_590
        composeRule.waitForIdle()
        bubble().assertContentDescriptionEquals("26 hours 30 minutes left")
        bubble().assert(hasText("26h 30m left"))
    }

    @Test
    fun touchesOnTheCapsuleReachTheMapBeneath() {
        val mapTouches = mutableListOf<Offset>()
        composeRule.setContent {
            OpenHikesTheme {
                Box(modifier = Modifier.size(300.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitEachGesture { mapTouches += awaitFirstDown(requireUnconsumed = false).position }
                            }
                    )
                    WalkTimeLeftBubble(minutesLeft = 85, modifier = Modifier.align(Alignment.Center))
                }
            }
        }

        bubble().performTouchInput { click(center) }
        bubble().performTouchInput { swipeLeft() }

        assertThat(mapTouches).hasSize(2)
        bubble().assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun capsuleNotShownInFullIsSilent() {
        composeRule.setContent {
            OpenHikesTheme { WalkTimeLeftBubble(minutesLeft = 12, isSpoken = false) }
        }

        bubble().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
    }

    @Test
    fun coversDotOnlyWhenTheDotFallsWithinTheCapsuleAndItsClearance() {
        val anchor = Offset(200f, 300f)
        val bubble = Size(120f, 40f)

        // Halfway along a long way ahead: the dot is far off.
        assertThat(walkTimeLeftCoversDot(anchor, bubble, dot = Offset(200f, 600f), clearance = 16f)).isFalse()
        // Beside the capsule, just outside its clearance on either side.
        assertThat(walkTimeLeftCoversDot(anchor, bubble, dot = Offset(277f, 300f), clearance = 16f)).isFalse()
        assertThat(walkTimeLeftCoversDot(anchor, bubble, dot = Offset(123f, 300f), clearance = 16f)).isFalse()
        assertThat(walkTimeLeftCoversDot(anchor, bubble, dot = Offset(200f, 337f), clearance = 16f)).isFalse()
        // Under it, or within the clearance around it.
        assertThat(walkTimeLeftCoversDot(anchor, bubble, dot = Offset(200f, 300f), clearance = 16f)).isTrue()
        assertThat(walkTimeLeftCoversDot(anchor, bubble, dot = Offset(275f, 300f), clearance = 16f)).isTrue()
        assertThat(walkTimeLeftCoversDot(anchor, bubble, dot = Offset(200f, 335f), clearance = 16f)).isTrue()
    }

    private fun bubble() = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TIME_LEFT, useUnmergedTree = true)
}
