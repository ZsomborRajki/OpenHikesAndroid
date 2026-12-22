package app.openhikes.shell

import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A request to go back past a screen that may hold Back is saved with the back stack it has already
 * trimmed, so turning the phone before that screen answers does not lose it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShellReturnRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val restorationTester = StateRestorationTester(composeRule)
    private lateinit var controllers: ShellNavControllers

    @Test
    fun aRequestTrailMakerHasNotTakenYetIsStillPutToItAfterRecreation() {
        restorationTester.setContent {
            controllers = rememberShellNavControllers(startsWithExpandedSheet = true, layout = ShellLayout.BOTTOM_SHEET)
        }
        val before = composeRule.runOnIdle {
            controllers.navigator.navigate(RecordingRoute)
            controllers.navigator.navigate(TrailMakerRoute)
            controllers.returnToOrOpen(RecordingRoute, exitSearch = {})
            controllers
        }

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.runOnIdle {
            assertThat(controllers).isNotSameInstanceAs(before)
            assertThat(controllers.backStack.toList())
                .containsExactly(MapHomeRoute, RecordingRoute, TrailMakerRoute)
                .inOrder()
            assertThat(controllers.navigator.backRequestedOn).isEqualTo(TrailMakerRoute)
        }
    }
}
