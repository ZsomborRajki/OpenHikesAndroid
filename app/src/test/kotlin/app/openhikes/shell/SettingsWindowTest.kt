package app.openhikes.shell

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.width
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsWindowTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var backs = 0

    @Test
    fun leavingForTheMapFollowsTheBackGestureAndACancelledOneChangesNothing() {
        show(leadsToMap = true)
        val full = pageWidth()

        back {
            dispatchOnBackStarted(event(progress = 0f))
            dispatchOnBackProgressed(event(progress = 1f))
        }
        assertThat(pageWidth()).isLessThan(full)
        assertThat(backs).isEqualTo(0)

        back { dispatchOnBackCancelled() }
        assertThat(pageWidth()).isWithin(1f).of(full)
        assertThat(backs).isEqualTo(0)

        back {
            dispatchOnBackStarted(event(progress = 0f))
            dispatchOnBackProgressed(event(progress = 1f))
            onBackPressed()
        }
        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun aPageThatLeadsBackToSettingsLeavesTheGestureToTheNavigationDisplay() {
        show(leadsToMap = false)

        composeRule.runOnUiThread {
            assertThat(composeRule.activity.onBackPressedDispatcher.hasEnabledCallbacks()).isFalse()
        }
    }

    private fun show(leadsToMap: Boolean) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsWindow(leadsToMap = leadsToMap, onBack = { backs++ }) {
                    Box(modifier = Modifier.fillMaxSize().testTag(PAGE))
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun pageWidth(): Float = composeRule.onNodeWithTag(PAGE).getBoundsInRoot().width.value

    private fun back(action: OnBackPressedDispatcher.() -> Unit) {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.action() }
        composeRule.waitForIdle()
    }

    private fun event(progress: Float) = BackEventCompat(
        touchX = 0f,
        touchY = 0f,
        progress = progress,
        swipeEdge = BackEventCompat.EDGE_LEFT
    )

    private companion object {
        const val PAGE = "page"
    }
}
