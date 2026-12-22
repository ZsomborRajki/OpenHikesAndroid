package app.openhikes.feature.trailmaker

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.test.espresso.Espresso
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Trail Maker's trail name question and stop search each hold the keyboard in a window of
 * their own (#393): Tab, Shift+Tab and the arrows never take focus to the Trail Maker behind,
 * their field has focus as they open, and Back and a tap outside close them as before.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailMakerQuestionWindowsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val actions = mutableListOf<TrailMakerAction>()

    @Test
    fun theTrailNameQuestionKeepsFocusInItsWindow() {
        show(TrailMakerUiState(showNameDialog = true), nameDraft = "Saturday Ridge")

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME).assertIsFocused()
        assertKeysStayIn(hasAnyAncestor(isDialog()), keyTarget = OpenHikesTestTags.TRAIL_DRAFT_NAME)
        composeRule.onNode(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN) and hasAnyAncestor(isDialog()))
            .assertDoesNotExist()
    }

    @Test
    fun theTrailNameQuestionClosesOnBackAndOnATapOutside() {
        show(TrailMakerUiState(showNameDialog = true))

        Espresso.pressBack()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).performTouchInput { click(Offset(OUTSIDE_TAP_PX, OUTSIDE_TAP_PX)) }
        composeRule.waitForIdle()

        assertThat(actions).containsExactly(TrailMakerAction.DismissNameDialog, TrailMakerAction.DismissNameDialog)
    }

    @Test
    fun theStopSearchKeepsFocusInItsWindow() {
        show(stopSearch = TrailStopSearchUiState(TrailStopSearchTarget.Open(TrailStopRole.Start)))

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_STOP_SEARCH_FIELD).assertIsFocused()
        assertKeysStayIn(hasAnyAncestor(isDialog()), keyTarget = OpenHikesTestTags.TRAIL_STOP_SEARCH_FIELD)
        composeRule.onNode(hasTestTag(OpenHikesTestTags.TRAIL_STOP_SEARCH_SHEET) and hasAnyAncestor(isDialog()))
            .assertExists()
    }

    @Test
    fun theStopSearchClosesOnBackAndOnATapOutside() {
        show(stopSearch = TrailStopSearchUiState(TrailStopSearchTarget.Open(TrailStopRole.Start)))

        Espresso.pressBack()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).performTouchInput { click(Offset(centerX, bottom - OUTSIDE_TAP_PX)) }
        composeRule.waitForIdle()

        assertThat(actions).containsExactly(TrailMakerAction.CloseStopSearch, TrailMakerAction.CloseStopSearch)
    }

    private fun assertKeysStayIn(window: SemanticsMatcher, keyTarget: String) {
        val presses = listOf<KeyInjectionScope.() -> Unit>(
            { pressKey(Key.Tab) },
            { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } },
            { pressKey(Key.DirectionDown) },
            { pressKey(Key.DirectionUp) }
        )
        for (press in presses) {
            repeat(TRAVERSAL_PRESSES) {
                composeRule.onNodeWithTag(keyTarget, useUnmergedTree = true).performKeyInput(press)
                val focused = composeRule.onAllNodes(isFocused()).fetchSemanticsNodes().size
                val focusedInWindow = composeRule.onAllNodes(isFocused() and window).fetchSemanticsNodes().size
                assertThat(focusedInWindow).isEqualTo(focused)
            }
        }
    }

    private fun show(
        uiState: TrailMakerUiState = TrailMakerUiState(),
        nameDraft: String = "",
        stopSearch: TrailStopSearchUiState? = null
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = uiState,
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = { actions.add(it) },
                    nameDraft = { nameDraft },
                    stopSearch = { stopSearch }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val TRAVERSAL_PRESSES = 6
        const val OUTSIDE_TAP_PX = 4f
    }
}
