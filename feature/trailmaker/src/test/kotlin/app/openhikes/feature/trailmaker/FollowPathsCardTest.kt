package app.openhikes.feature.trailmaker

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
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
class FollowPathsCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theCardIsOneNamedSwitchForTalkBackAndIsSwitchedAnywhereOnIt() {
        var snaps by mutableStateOf(true)
        var enabled by mutableStateOf(true)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                FollowPathsCard(snapsToPaths = snaps, enabled = enabled, onToggle = { snaps = it })
            }
        }

        composeRule.onAllNodes(isToggleable() or hasClickAction()).assertCountEquals(1)
        val card = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SNAP)
        card.assertTextEquals(
            "Follow Paths",
            "Legs run along paths mapped in OpenStreetMap. Turn this off to draw straight lines."
        )
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()

        card.performTouchInput { click(centerLeft.copy(x = centerLeft.x + 24.dp.toPx())) }
        card.assertIsOff()

        enabled = false
        card.assertIsNotEnabled()
        card.performTouchInput { click() }
        card.assertIsOff()
    }
}
