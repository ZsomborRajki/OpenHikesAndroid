package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SheetHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun closeHeaderPutsTheTitleFirstAndTheCloseButtonAtTheTrailingEdge() {
        var closes = 0
        setHeader(navigation = SheetHeaderNavigation.CLOSE, onNavigate = { closes += 1 })

        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)
        val close = bounds(NAVIGATION_TAG)

        assertThat(title.left).isLessThan(action.left)
        assertThat(action.right).isAtMost(close.left)
        assertThat(close.right).isAtMost(HEADER_WIDTH)
        composeRule.onNodeWithTag(NAVIGATION_TAG).assertContentDescriptionEquals("Close").performClick()
        assertThat(closes).isEqualTo(1)
    }

    @Test
    fun backHeaderPutsTheArrowBeforeTheTitleAndActionsAfterIt() {
        var backs = 0
        setHeader(navigation = SheetHeaderNavigation.BACK, onNavigate = { backs += 1 })

        val back = bounds(NAVIGATION_TAG)
        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)

        assertThat(back.right).isAtMost(title.left)
        assertThat(title.right).isAtMost(action.left)
        composeRule.onNodeWithTag(NAVIGATION_TAG).assertContentDescriptionEquals("Back").performClick()
        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun closeButtonKeepsAFullTouchTarget() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE)

        val button = bounds(NAVIGATION_TAG)
        assertThat(button.width).isAtLeast(MIN_TOUCH_TARGET)
        assertThat(button.height).isAtLeast(MIN_TOUCH_TARGET)
    }

    @Test
    fun backButtonKeepsAFullTouchTarget() {
        setHeader(navigation = SheetHeaderNavigation.BACK)

        val button = bounds(NAVIGATION_TAG)
        assertThat(button.width).isAtLeast(MIN_TOUCH_TARGET)
        assertThat(button.height).isAtLeast(MIN_TOUCH_TARGET)
    }

    @Test
    fun titleIsAHeadingThatStaysOnOneLineBesideItsButtons() {
        setHeader(
            navigation = SheetHeaderNavigation.CLOSE,
            title = "A very long hike title that cannot possibly fit beside two buttons on a phone"
        )

        composeRule.onNodeWithTag(TITLE_TAG)
            .assertIsDisplayed()
            .assert(SemanticsMatcher("is a heading") { it.config.getOrNull(SemanticsProperties.Heading) != null })
        val title = bounds(TITLE_TAG)
        assertThat(title.right).isAtMost(bounds(ACTION_TAG).left)
        composeRule.onNodeWithTag(ACTION_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(NAVIGATION_TAG).assertIsDisplayed()
    }

    @Test
    fun subtitleSitsUnderTheTitleAndContextActionsUnderTheHeaderRow() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetHeader(
                    title = "Recording",
                    navigation = SheetHeaderNavigation.BACK,
                    onNavigate = {},
                    navigationTestTag = NAVIGATION_TAG,
                    titleTestTag = TITLE_TAG,
                    contextActions = SheetContextActions(showAddPlace = true),
                    subtitle = { Text(text = "Paused", modifier = Modifier.testTag(SUBTITLE_TAG)) }
                )
            }
        }

        val title = bounds(TITLE_TAG)
        val subtitle = bounds(SUBTITLE_TAG)
        val chip = bounds(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON)
        assertThat(subtitle.top).isAtLeast(title.bottom)
        assertThat(subtitle.left).isEqualTo(title.left)
        assertThat(chip.top).isAtLeast(subtitle.bottom)
        assertThat(chip.top).isAtLeast(bounds(NAVIGATION_TAG).bottom)
    }

    @Test
    fun navigationCanBeDisabledAndRelabeledByTheScreen() {
        var cancels = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetHeader(
                    title = "New Place",
                    navigation = SheetHeaderNavigation.BACK,
                    onNavigate = { cancels += 1 },
                    navigationTestTag = NAVIGATION_TAG,
                    navigationEnabled = false,
                    navigationDescription = "Cancel"
                )
            }
        }

        composeRule.onNodeWithTag(NAVIGATION_TAG)
            .assertContentDescriptionEquals("Cancel")
            .assertIsNotEnabled()
            .performClick()
        assertThat(cancels).isEqualTo(0)
    }

    private fun setHeader(
        navigation: SheetHeaderNavigation,
        title: String = "Thumsee Loop",
        onNavigate: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(HEADER_WIDTH)) {
                    SheetHeader(
                        title = title,
                        navigation = navigation,
                        onNavigate = onNavigate,
                        navigationTestTag = NAVIGATION_TAG,
                        titleTestTag = TITLE_TAG
                    ) {
                        Text(text = "Save", modifier = Modifier.testTag(ACTION_TAG))
                    }
                }
            }
        }
    }

    private fun bounds(tag: String): DpRect = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private companion object {
        const val NAVIGATION_TAG = "header-navigation"
        const val TITLE_TAG = "header-title"
        const val ACTION_TAG = "header-action"
        const val SUBTITLE_TAG = "header-subtitle"
        val HEADER_WIDTH = 360.dp
        val MIN_TOUCH_TARGET = 48.dp
    }
}
