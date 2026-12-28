package app.openhikes.core.map

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteTrimHandle
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class RoutePullGestureTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val events = mutableListOf<String>()

    private fun recordingHandler(events: MutableList<String>) = object : RouteEditMapInteractionHandler {
        override fun onDragHandle(handle: RouteTrimHandle, towards: GeoCoordinate) = Unit

        override fun onAdjustHandle(handle: RouteTrimHandle, direction: Int) = Unit

        override fun onBeginPull(coordinate: GeoCoordinate, reachMeters: Double): Boolean = events.add("begin")

        override fun onMovePull(coordinate: GeoCoordinate) {
            events.add("move")
        }

        override fun onEndPull(coordinate: GeoCoordinate, movedEnough: Boolean) {
            events.add(if (movedEnough) "commit" else "tap")
        }

        override fun onCancelPull() {
            events.add("cancel")
        }
    }

    private fun setRouteContent(
        replacement: () -> RouteEditMapInteractionHandler? = { null },
        hikeId: () -> String = { "hike" }
    ) {
        val owner = hikeId()
        val handler = recordingHandler(events)
        composeRule.setContent {
            RoutePullGestureLayer(
                screenToCoordinate = { GeoCoordinate(47.0 + it.y * 0.0001, 12.0 + it.x * 0.0001) },
                metersPerDpAtLatitude = { 2.0 },
                hikeId = hikeId(),
                handlerProvider = { replacement() ?: handler.takeIf { hikeId() == owner } },
                onPanLockChanged = { events.add(if (it) "lock" else "unlock") },
                modifier = Modifier.size(300.dp).testTag("route")
            )
        }
    }

    @Test
    fun replacingTheHandlerDuringTheHoldCannotStartAPullInTheNewEditor() {
        var replacement: RouteEditMapInteractionHandler? = null
        setRouteContent(replacement = { replacement })
        val route = composeRule.onNodeWithTag("route")
        route.performTouchInput { down(center) }
        composeRule.runOnIdle { replacement = recordingHandler(events) }
        route.performTouchInput {
            advanceEventTime(PULL_PRESS_TIMEOUT_MS + 50L)
            moveBy(Offset(width / 4f, 0f))
            up()
        }
        composeRule.runOnIdle { assertThat(events).isEmpty() }
    }

    @Test
    fun replacingTheHandlerForTheSameHikeBeforeLiftCancelsTheOriginalPull() {
        var replacement: RouteEditMapInteractionHandler? = null
        val newEvents = mutableListOf<String>()
        setRouteContent(replacement = { replacement })
        val route = composeRule.onNodeWithTag("route")
        route.performTouchInput {
            down(center)
            advanceEventTime(PULL_PRESS_TIMEOUT_MS + 50L)
            moveBy(Offset(width / 4f, 0f))
        }
        composeRule.runOnIdle { replacement = recordingHandler(newEvents) }
        route.performTouchInput { up() }
        composeRule.runOnIdle {
            assertThat(events).containsExactly("begin", "lock", "move", "cancel", "unlock").inOrder()
            assertThat(newEvents).isEmpty()
        }
    }

    @Test
    fun replacingTheHikeMidPullCancelsBeforeUnlockingPan() {
        val hikeId = mutableStateOf("first")
        setRouteContent { hikeId.value }
        val route = composeRule.onNodeWithTag("route")
        route.performTouchInput {
            down(center)
            advanceEventTime(PULL_PRESS_TIMEOUT_MS + 50L)
            moveBy(Offset(width / 4f, 0f))
        }

        composeRule.runOnIdle { hikeId.value = "second" }
        composeRule.runOnIdle {
            assertThat(events).containsExactly("begin", "lock", "move", "cancel", "unlock").inOrder()
        }
        route.performTouchInput { up() }
        composeRule.runOnIdle { assertThat(events).hasSize(5) }
    }

    @Test
    fun cancellingReleasesPanWithoutCommittingAndTheNextLiftCommits() {
        setRouteContent()
        val route = composeRule.onNodeWithTag("route")
        route.performTouchInput {
            down(center)
            advanceEventTime(PULL_PRESS_TIMEOUT_MS + 50L)
            moveBy(Offset(width / 4f, 0f))
            cancel()
        }
        composeRule.runOnIdle {
            assertThat(events).containsExactly("begin", "lock", "move", "cancel", "unlock").inOrder()
            events.clear()
        }
        route.performTouchInput {
            down(center)
            advanceEventTime(PULL_PRESS_TIMEOUT_MS + 50L)
            moveBy(Offset(width / 4f, 0f))
            up()
        }
        composeRule.runOnIdle {
            assertThat(events).containsExactly("begin", "lock", "move", "commit", "unlock").inOrder()
        }
    }
}
