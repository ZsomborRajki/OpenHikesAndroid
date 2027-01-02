package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a [SheetHeader] leaves out at double the text size while the sheet is too low to show it whole. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class SheetHeaderLoweredTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var sheetHeight by mutableStateOf(LOWERED_HEIGHT)

    @Test
    fun aLoweredSheetShowsTheLoweredActionInPlaceOfTheRowItsEdgeWouldCut() {
        setHeader(hidesCutRows = true)

        composeRule.onNodeWithTag(ACTION_TAG).assertIsNotDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).assertIsNotDisplayed()
        composeRule.onNodeWithTag(LOWERED_ACTION_TAG).assertIsDisplayed()
        val action = bounds(LOWERED_ACTION_TAG)
        assertThat(action.bottom).isAtMost(LOWERED_HEIGHT)
        assertThat(action.left).isAtLeast(bounds(TITLE_TAG).right)
        assertThat(action.right).isAtMost(bounds(NAVIGATION_TAG).left)
    }

    @Test
    fun theRowReturnsOnceTheSheetIsHighEnoughForAllOfIt() {
        setHeader(hidesCutRows = true)

        composeRule.runOnIdle { sheetHeight = 300.dp }

        composeRule.onNodeWithTag(ACTION_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(LOWERED_ACTION_TAG).assertIsNotDisplayed()
    }

    @Test
    fun aTitleEndsAfterItsLastWholeLine() {
        setHeader(hidesCutRows = true, singleLineTitle = false)

        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(TITLE_TAG)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertThat(layouts.single().lineCount).isEqualTo(2)
        assertThat(layouts.single().isLineEllipsized(1)).isTrue()
        // The blank below the letters of the last line may pass the edge.
        assertThat(bounds(TITLE_TAG).bottom).isAtMost(LOWERED_HEIGHT + 2.dp)
    }

    @Test
    fun aSidePanelLeavesNothingOut() {
        setHeader(hidesCutRows = false)

        composeRule.onNodeWithTag(ACTION_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(LOWERED_ACTION_TAG).assertDoesNotExist()
    }

    private fun setHeader(hidesCutRows: Boolean, singleLineTitle: Boolean = true) {
        composeRule.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(
                LocalDensity provides Density(density, fontScale = 2f),
                LocalSheetHidesCutRows provides hidesCutRows
            ) {
                OpenHikesTheme(dynamicColor = false) {
                    Column(modifier = Modifier.width(360.dp).height(sheetHeight)) {
                        SheetHeader(
                            title = "Thumsee, Listsee and Höllenbachalm Loop from Bad Reichenhall",
                            navigation = SheetHeaderNavigation.CLOSE,
                            onNavigate = {},
                            navigationTestTag = NAVIGATION_TAG,
                            titleTestTag = TITLE_TAG,
                            singleLineTitle = singleLineTitle,
                            contextActions = SheetContextActions(showAddPlace = true),
                            loweredAction = {
                                FilledTonalIconButton(
                                    onClick = {},
                                    modifier = Modifier.testTag(LOWERED_ACTION_TAG)
                                ) { Text(text = "S") }
                            }
                        ) {
                            FilledTonalButton(onClick = {}, modifier = Modifier.testTag(ACTION_TAG)) {
                                Text(text = "Start Hike")
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }
    }

    private fun bounds(tag: String): DpRect = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private companion object {
        const val TITLE_TAG = "header-title"
        const val NAVIGATION_TAG = "header-navigation"
        const val ACTION_TAG = "header-action"
        const val LOWERED_ACTION_TAG = "header-lowered-action"

        /** What the lowered sheet leaves a header under its handle at this text size. */
        val LOWERED_HEIGHT = 98.dp
    }
}
