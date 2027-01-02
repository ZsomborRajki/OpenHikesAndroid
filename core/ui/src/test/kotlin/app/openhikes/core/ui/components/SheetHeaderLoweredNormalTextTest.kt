package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a [SheetHeader] leaves out on the lowered sheet at the normal text size, and what it must not. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class SheetHeaderLoweredNormalTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun twoLinesBesideTheActionsStayWholeWhereALineIsNotAWholeNumberOfPixels() {
        setHeader(title = "Thumsee Loop from Bad Reichenhall") { Action(width = 48.dp) }

        val title = titleLayout()
        assertThat(title.lineCount).isEqualTo(2)
        assertThat(title.hasVisualOverflow).isFalse()
        composeRule.onNodeWithTag(ACTION_TAG).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "+480dpi")
    fun aTitleCenteredOnCloseEndsBeforeALineTheEdgeWouldCut() {
        setHeader(title = "Thumsee, Listsee and Höllenbachalm Loop from Bad Reichenhall")

        assertThat(titleLayout().lineCount).isEqualTo(1)
        assertThat(titleLayout().isLineEllipsized(0)).isTrue()
    }

    @Test
    fun actionsOnTwoLinesBesideAShortTitleAreLeftOutForTheLoweredAction() {
        setHeader(title = "Loop") {
            Action(width = 180.dp)
            Action(width = 180.dp, tag = SECOND_ACTION_TAG)
        }

        assertLeftOut(ACTION_TAG)
        assertLeftOut(SECOND_ACTION_TAG)
        assertThat(bottomOf(LOWERED_ACTION_TAG)).isAtMost(LOWERED_HEIGHT)
        assertThat(bottomOf(TITLE_TAG)).isAtMost(LOWERED_HEIGHT)
    }

    @Test
    fun actionsThatLeaveTheSubtitleTooLittleWidthForOneLineGiveItTheirs() {
        setHeader(title = "Live", subtitle = "Waiting for a GPS position") { Action(width = 200.dp) }

        assertLeftOut(ACTION_TAG)
        // Two dp of the blank below its letters may pass the edge.
        assertThat(bottomOf(SUBTITLE_TAG)).isAtMost(LOWERED_HEIGHT + 3.dp)
    }

    @Composable
    private fun Action(width: Dp, tag: String = ACTION_TAG) = Box(Modifier.size(width, 48.dp).testTag(tag))

    private fun setHeader(title: String, subtitle: String? = null, actions: @Composable () -> Unit = {}) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalSheetHidesCutRows provides true) {
                    Column(modifier = Modifier.width(360.dp).height(LOWERED_HEIGHT)) {
                        SheetHeader(
                            title = title,
                            navigation = SheetHeaderNavigation.CLOSE,
                            onNavigate = {},
                            navigationTestTag = "header-navigation",
                            titleTestTag = TITLE_TAG,
                            subtitle = subtitle?.let { text ->
                                {
                                    Text(
                                        text = text,
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.testTag(SUBTITLE_TAG)
                                    )
                                }
                            },
                            loweredAction = { Action(width = 48.dp, tag = LOWERED_ACTION_TAG) }
                        ) { actions() }
                        Box(modifier = Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }
    }

    private fun titleLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(TITLE_TAG)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun assertLeftOut(tag: String) {
        assertThat(composeRule.onNodeWithTag(tag).fetchSemanticsNode().layoutInfo.isPlaced).isFalse()
    }

    private fun bottomOf(tag: String): Dp = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().bottom

    private companion object {
        const val TITLE_TAG = "header-title"
        const val SUBTITLE_TAG = "header-subtitle"
        const val ACTION_TAG = "header-action"
        const val SECOND_ACTION_TAG = "header-second-action"
        const val LOWERED_ACTION_TAG = "header-lowered-action"

        /** What the lowered sheet leaves a header under its handle at the normal text size. */
        val LOWERED_HEIGHT = 64.dp
    }
}
