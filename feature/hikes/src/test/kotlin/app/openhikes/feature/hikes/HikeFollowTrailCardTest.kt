package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HikeFollowTrailCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theRowIsOneNamedSwitchForTalkBackAndIsSwitchedAnywhereOnIt() {
        var follows by mutableStateOf(true)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeFollowTrailCard(enabled = follows, onToggle = { follows = it })
            }
        }

        composeRule.onAllNodes(isToggleable() or hasClickAction()).assertCountEquals(1)
        val row = composeRule.onNodeWithTag(OpenHikesTestTags.FOLLOW_TRAIL_SWITCH)
        row.assertTextEquals("Follow This Trail", "Tracks progress on this trail automatically")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()

        row.performTouchInput { click(centerLeft.copy(x = centerLeft.x + 24.dp.toPx())) }
        row.assertIsOff()
    }
}
