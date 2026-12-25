package app.openhikes.core.ui.components

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirstRunTipCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersTitleMessageAndCloseButtonForInlineTip() {
        var dismissed = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                FirstRunTipCard(
                    tip = FirstRunTip.COMMUNITY_TAB,
                    onDismiss = { dismissed = true }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.COMMUNITY_TAB.stableId))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Find Trails", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTipClose(FirstRunTip.COMMUNITY_TAB.stableId))
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Close")
            .performClick()

        assertThat(dismissed).isTrue()
    }

    @Test
    fun rendersMapOverlayTipWithPointerAndCustomTag() {
        var dismissed = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                FirstRunTipCard(
                    tip = FirstRunTip.RECORD_HIKE,
                    style = FirstRunTipStyle.MAP_OVERLAY,
                    pointerEdge = TipPointerEdge.END_BOTTOM,
                    cardTestTag = OpenHikesTestTags.MAP_TIP,
                    onDismiss = { dismissed = true }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TIP).assertIsDisplayed()
        composeRule.onNodeWithText("Record a Hike", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTipClose(FirstRunTip.RECORD_HIKE.stableId))
            .performClick()

        assertThat(dismissed).isTrue()
    }

    @Test
    fun trailMakerTipsDescribeAndroidHoldDragAndTimeBubbleGestures() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                androidx.compose.foundation.layout.Column {
                    FirstRunTipCard(tip = FirstRunTip.MAKER_MAP_STOPS, onDismiss = {})
                    FirstRunTipCard(tip = FirstRunTip.MAKER_ROUTE_CHOICE, onDismiss = {})
                }
            }
        }

        composeRule.onNodeWithText("Press and hold a stop pin, then drag it.", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Tap an alternative’s time bubble to use that route.", substring = true)
            .assertIsDisplayed()
    }
}
