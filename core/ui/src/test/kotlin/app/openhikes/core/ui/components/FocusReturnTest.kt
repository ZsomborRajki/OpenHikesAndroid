package app.openhikes.core.ui.components

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class FocusReturnTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var covered by mutableStateOf(false)
    private var inputMode by mutableStateOf(InputMode.Keyboard)
    private var listHeight by mutableStateOf(TILE_SIZE * 2)
    private lateinit var focusManager: FocusManager

    @Test
    fun aControlOpenedFromTheKeyboardHasFocusAgainOnceTheScreenOverItCloses() {
        showScreens()
        composeRule.onNodeWithTag(SECOND_TILE).requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertDoesNotExist()

        covered = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertIsFocused()
    }

    @Test
    fun aControlOpenedByTouchLeavesFocusAlone() {
        showScreens()

        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()
        covered = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SECOND_TILE).assertIsNotFocused()
        composeRule.onNodeWithTag(FIRST_TILE).assertIsNotFocused()
    }

    @Test
    fun aControlOpenedWithTalkBackLeavesFocusAlone() {
        turnTalkBackOn()
        showScreens(inputMode = InputMode.Touch)

        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()
        covered = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SECOND_TILE).assertIsNotFocused()
    }

    @Test
    fun aRowOpenedFromTheKeyboardHasFocusAgainOnceItsListIsBack() {
        showList()
        composeRule.onNodeWithTag(SECOND_TILE).requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertDoesNotExist()

        covered = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertIsFocused()
    }

    @Test
    fun talkBackIsToldThatTheRowItOpenedHasFocusAgain() {
        turnTalkBackOn()
        showList(inputMode = InputMode.Touch)
        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()

        covered = false
        composeRule.waitForIdle()

        val row = composeRule.onNodeWithTag(SECOND_TILE).assertIsFocused().fetchSemanticsNode().id
        assertThat(controlsReportedFocused().last()).isEqualTo(row)
    }

    @Test
    fun talkBackWaitsForTheListToHaveRoomBeforeItGetsFocusBack() {
        turnTalkBackOn()
        showList(inputMode = InputMode.Touch)
        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()
        listHeight = 0.dp
        covered = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertIsNotFocused()

        listHeight = TILE_SIZE * 2
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun aKeyboardStillKeepsTheReturnedRowInViewWhileTalkBackIsOn() {
        turnTalkBackOn()
        showList(inputMode = InputMode.Keyboard)
        composeRule.onNodeWithTag(SECOND_TILE).requestFocus()
        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()
        covered = false
        composeRule.onNodeWithTag(SECOND_TILE).assertIsFocused()

        listHeight = TILE_SIZE
        composeRule.onNodeWithTag(SECOND_TILE).assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithTag(FIRST_TILE).assertIsNotDisplayed()
    }

    @Test
    fun aRowThatGotFocusBackForTalkBackRefusesItAgainOnceFocusMovesOn() {
        turnTalkBackOn()
        showList(inputMode = InputMode.Touch)
        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()
        covered = false
        composeRule.waitForIdle()

        composeRule.runOnIdle { focusManager.clearFocus() }
        composeRule.onNodeWithTag(SECOND_TILE).performSemanticsAction(SemanticsActions.RequestFocus)

        composeRule.onNodeWithTag(SECOND_TILE).assertIsNotFocused()
    }

    @Test
    fun aListLetsTheRowTalkBackWasLedToGoOutOfViewAndFollowsTheKeyboardAfterwards() {
        turnTalkBackOn()
        showList(inputMode = InputMode.Touch)
        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()
        covered = false
        composeRule.onNodeWithTag(SECOND_TILE).assertIsFocused()

        listHeight = TILE_SIZE
        composeRule.onNodeWithTag(FIRST_TILE).assertIsDisplayed()

        inputMode = InputMode.Keyboard
        composeRule.onNodeWithTag(FIRST_TILE).requestFocus()
        composeRule.onNodeWithTag(SECOND_TILE).requestFocus()
        composeRule.onNodeWithTag(SECOND_TILE).assertIsFocused().assertIsDisplayed()
        composeRule.onNodeWithTag(FIRST_TILE).assertIsNotDisplayed()
    }

    /** Two tiles on a screen that a second screen replaces, as the back stack swaps them. */
    private fun showScreens(inputMode: InputMode = InputMode.Keyboard) = setContent(inputMode) {
        val holder = rememberSaveableStateHolder()
        if (covered) {
            holder.SaveableStateProvider("viewer") { Text("Photo") }
        } else {
            holder.SaveableStateProvider("hike") {
                Column { TILES.forEach { tag -> Tile(tag, rememberFocusReturn()) } }
            }
        }
    }

    /** Two rows of a list that a card replaces within one screen, taking the rows' saved state with them. */
    private fun showList(inputMode: InputMode = InputMode.Keyboard) = setContent(inputMode) {
        val opened = rememberFocusReturnKey()
        if (covered) {
            Text("Card")
        } else {
            RowFocusReturnList(opened) {
                Column(modifier = Modifier.height(listHeight).verticalScroll(rememberScrollState())) {
                    TILES.forEach { tag -> Tile(tag, rememberRowFocusReturn(tag, opened)) }
                }
            }
        }
    }

    private fun setContent(inputMode: InputMode, content: @Composable () -> Unit) {
        this.inputMode = inputMode
        composeRule.setContent {
            focusManager = LocalFocusManager.current
            CompositionLocalProvider(LocalInputModeManager provides FixedInputMode(this.inputMode), content = content)
        }
    }

    @Composable
    private fun Tile(tag: String, focusReturn: FocusReturn) {
        Text(
            text = tag,
            modifier = Modifier
                .size(TILE_SIZE)
                .then(focusReturn.modifier)
                .clickable {
                    focusReturn.opening()
                    covered = true
                }
                .testTag(tag)
        )
    }

    private val accessibilityManager
        get() = shadowOf(
            ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
        )

    /** Turns TalkBack on as far as Compose can tell, so it reports what TalkBack would be told. */
    private fun turnTalkBackOn() {
        accessibilityManager.setEnabled(true)
        accessibilityManager.setTouchExplorationEnabled(true)
        accessibilityManager.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    /** The semantics ids of what TalkBack was told has taken the focus, which is what it follows, in order. */
    private fun controlsReportedFocused(): List<Int> = accessibilityManager.sentAccessibilityEvents
        .filter { event -> event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED }
        // A node inside a view is named by the upper half of its source, which Android keeps hidden.
        .map { event ->
            (ReflectionHelpers.callInstanceMethod<Long>(event, "getSourceNodeId") shr Int.SIZE_BITS).toInt()
        }

    /** A device worked in one way only: by touch, where a control that is only clicked takes no focus, or by keys. */
    private class FixedInputMode(override val inputMode: InputMode) : InputModeManager {
        override fun requestInputMode(inputMode: InputMode): Boolean = false
    }

    private companion object {
        const val FIRST_TILE = "first"
        const val SECOND_TILE = "second"
        val TILE_SIZE = 48.dp
        val TILES = listOf(FIRST_TILE, SECOND_TILE)
    }
}
