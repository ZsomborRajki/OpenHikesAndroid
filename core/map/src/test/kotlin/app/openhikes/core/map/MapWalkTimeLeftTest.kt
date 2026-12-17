package app.openhikes.core.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
