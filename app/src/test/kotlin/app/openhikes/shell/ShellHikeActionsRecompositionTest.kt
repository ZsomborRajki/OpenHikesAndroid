package app.openhikes.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.HikeDetailMapActions
import app.openhikes.core.ui.navigation.HikeDetailRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The place for a hike's actions follows the hike and the layout, and the shell runs once for each change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShellHikeActionsRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var controllers: ShellNavControllers
    private var layout by mutableStateOf(ShellLayout.BOTTOM_SHEET)
    private val drawn = mutableListOf<HikeDetailMapActions?>()

    @Test
    fun openingAndClosingAHikeRunsTheShellOnceEach() {
        setContent()

        composeRule.runOnIdle { controllers.navigator.navigate(HikeDetailRoute(HikeId("hike-1"))) }
        val opened = passes().single()
        assertThat(opened).isNotNull()
        assertThat(opened).isSameInstanceAs(controllers.navigator.hikeDetailMapActions())

        composeRule.runOnIdle { controllers.navigator.pop() }
        val closed = passes().single()
        assertThat(closed).isNotSameInstanceAs(opened)
    }

    @Test
    fun theActionsLeaveTheMapWithTheBottomSheet() {
        setContent()
        composeRule.runOnIdle { controllers.navigator.navigate(HikeDetailRoute(HikeId("hike-1"))) }
        passes()

        composeRule.runOnIdle { layout = ShellLayout.SIDE_PANEL }
        assertThat(passes().single()).isNull()

        composeRule.runOnIdle { layout = ShellLayout.BOTTOM_SHEET }
        assertThat(passes().single()).isNotNull()
    }

    private fun setContent() {
        composeRule.setContent {
            controllers = rememberShellNavControllers(startsWithExpandedSheet = true, layout = layout)
            drawn += controllers.hikeDetailMapActions
        }
        passes()
    }

    /** What the shell was given in each pass since the last call. */
    private fun passes(): List<HikeDetailMapActions?> = composeRule.runOnIdle {
        drawn.toList().also { drawn.clear() }
    }
}
