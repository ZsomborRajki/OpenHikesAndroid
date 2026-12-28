package app.openhikes.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class MapBottomSheetFocusTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theHandleCannotKeepOrRegainFocusWhileTheEmptySheetIsHidden() {
        var hidden by mutableStateOf(false)
        var detent by mutableStateOf(SheetDetent.PEEK)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapBottomSheet(
                    detent = detent,
                    onDetentChange = { detent = it },
                    onSheetTopOffsetChange = {},
                    isHidden = hidden
                ) {}
            }
        }
        val handle = composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)
        handle.requestFocus().assertIsFocused()
        composeRule.runOnIdle { hidden = true }

        fun enterLeavesSheetDown() {
            composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
            composeRule.runOnIdle { assertThat(detent).isEqualTo(SheetDetent.PEEK) }
        }
        enterLeavesSheetDown()
        composeRule.onRoot().performKeyInput { pressKey(Key.Tab) }
        enterLeavesSheetDown()
        composeRule.onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        enterLeavesSheetDown()

        composeRule.runOnIdle { hidden = false }
        composeRule.onRoot().performKeyInput { pressKey(Key.Tab) }
        handle.assertIsFocused()
        composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
        composeRule.runOnIdle { assertThat(detent).isEqualTo(SheetDetent.HALF) }
    }
}
