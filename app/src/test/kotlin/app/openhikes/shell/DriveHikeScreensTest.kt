package app.openhikes.shell

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.data.DriveLibraryChanges
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.RouteEditRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DriveHikeScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun syncWaitsForEveryOpenEditorEvenUnderAnotherScreenAndReleasesItOnExit() {
        val trail = HikeId("trail")
        val lake = HikeId("lake")
        val changes = DriveLibraryChanges()
        val open = mutableStateOf(true)
        val controllers = shellControllersOn(
            MapHomeRoute,
            HikeDetailRoute(trail),
            RouteEditRoute(trail),
            HikeDetailRoute(lake)
        )
        composeRule.setContent {
            if (open.value) DriveHikeScreens(controllers, changes)
        }
        composeRule.runOnIdle {
            assertThat(changes.editing).containsExactly(trail)
            controllers.navigator.navigate(AddHikePlaceRoute(lake, 47.7, 12.8))
        }
        composeRule.runOnIdle {
            assertThat(changes.editing).containsExactly(trail, lake)
            controllers.navigator.pop()
        }
        composeRule.runOnIdle {
            assertThat(changes.editing).containsExactly(trail)
            open.value = false
        }
        composeRule.runOnIdle { assertThat(changes.editing).isEmpty() }
    }
}
