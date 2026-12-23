package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.SettingsRoute
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** How Settings leaves for the home screen, in the place it has by the time it is closed. */
@RunWith(RobolectricTestRunner::class)
class FullWindowTransitionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val backStack = mutableStateListOf<NavKey>(MapHomeRoute, SettingsRoute)
    private var shellLayout by mutableStateOf(ShellLayout.SIDE_PANEL)

    @Test
    fun besideTheMapSettingsFadesIntoTheHomeScreen() {
        show()

        closeSettingsAndDrawAFewFrames()

        composeRule.onNodeWithTag(HOME).assertExists()
        composeRule.onNodeWithTag(SETTINGS).assertExists()
    }

    @Test
    fun aWindowNarrowedWhileSettingsWasOpenIsLeftAtOnce() {
        show()
        // The activity need not be made anew for this, and the back stack stays as it is.
        shellLayout = ShellLayout.BOTTOM_SHEET
        composeRule.waitForIdle()

        closeSettingsAndDrawAFewFrames()

        composeRule.onNodeWithTag(HOME).assertExists()
        composeRule.onNodeWithTag(SETTINGS).assertDoesNotExist()
    }

    private fun show() {
        composeRule.setContent {
            val transitions = remember { FullWindowTransitions(shellLayout = { shellLayout }) }
            val entries: (NavKey) -> NavEntry<NavKey> = { key ->
                NavEntry(key) {
                    Box(modifier = Modifier.fillMaxSize().testTag(if (key == SettingsRoute) SETTINGS else HOME))
                }
            }
            NavDisplay(
                backStack = backStack,
                transitionSpec = transitions.push,
                popTransitionSpec = transitions.pop,
                predictivePopTransitionSpec = transitions.predictivePop,
                entryProvider = entries.markingFullWindowEntries()
            )
        }
        composeRule.waitForIdle()
    }

    private fun closeSettingsAndDrawAFewFrames() {
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { backStack.removeAt(backStack.lastIndex) }
        repeat(FRAMES) {
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeByFrame()
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val HOME = "home"
        const val SETTINGS = "settings"
        const val FRAMES = 5
    }
}
