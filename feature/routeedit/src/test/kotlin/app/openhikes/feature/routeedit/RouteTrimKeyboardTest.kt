package app.openhikes.feature.routeedit

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class RouteTrimKeyboardTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var editor: RouteEditViewModel
    private val range get() = editor.rangeState.value
    private val start get() = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_START)
    private val end get() = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END)

    @Test
    fun tabVisitsBothEndsAndArrowsStayOnTheGripEvenAtTheRouteLimits() {
        openEditor()
        val total = range.totalMeters
        val back = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_BACK)
        back.requestFocus()
        back.press(Key.Tab)
        start.assertIsFocused()
        start.press(Key.DirectionLeft)
        start.assertIsFocused()
        assertThat(range.startMeters).isEqualTo(0.0)
        start.press(Key.DirectionRight)
        start.press(Key.Tab)
        end.assertIsFocused()
        end.press(Key.DirectionRight)
        end.assertIsFocused()
        assertThat(range.endMeters).isEqualTo(total)
        end.press(Key.DirectionLeft)
        end.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        start.assertIsFocused()
        assertThat(range.startMeters).isWithin(0.001).of(total * 0.02)
        assertThat(range.endMeters).isWithin(0.001).of(total * 0.98)

        for (grip in listOf(start, end)) {
            val actions = grip.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertThat(actions.map { it.label }).containsExactly("Move forward", "Move backward")
        }
    }

    @Test
    fun bothGripsRespectTheMinimumStretchAndCanOpenItAgain() {
        openEditor()
        composeRule.runOnIdle { editor.onAction(RouteEditAction.BeginStretch) }
        composeRule.waitForIdle()
        assertThat(editor.uiState.value.isSelectingStretch).isTrue()
        composeRule.runOnIdle { editor.onAction(RouteEditAction.MoveHandle(isStart = true, meters = range.endMeters)) }
        val selection = range
        assertThat(selection.endMeters - selection.startMeters).isWithin(0.001).of(10.0)

        start.requestFocus()
        start.press(Key.DirectionRight)
        start.assertIsFocused()
        start.press(Key.Tab)
        end.assertIsFocused()
        end.press(Key.DirectionLeft)
        end.assertIsFocused()
        assertThat(range).isEqualTo(selection)
        end.press(Key.DirectionRight)
        start.requestFocus()
        start.press(Key.DirectionLeft)
        composeRule.waitForIdle()
        assertThat(range.startMeters).isLessThan(selection.startMeters)
        assertThat(range.endMeters).isGreaterThan(selection.endMeters)
    }

    @Test
    fun savingTakesBothHandlesOutOfKeyboardTraversal() {
        val write = CompletableDeferred<Unit>()
        openEditor(write)
        end.requestFocus()
        end.press(Key.DirectionLeft)
        composeRule.runOnIdle { editor.onSave() }
        composeRule.waitUntil { editor.uiState.value.isSaving }
        val saving = range
        for (grip in listOf(start, end)) {
            val config = grip.assertIsNotEnabled().fetchSemanticsNode().config
            assertThat(config.contains(SemanticsActions.RequestFocus)).isFalse()
        }
        end.press(Key.DirectionLeft)
        composeRule.waitForIdle()
        assertThat(range).isEqualTo(saving)
        write.complete(Unit)
    }

    private fun SemanticsNodeInteraction.press(key: Key) = performKeyInput { pressKey(key) }

    private fun openEditor(write: CompletableDeferred<Unit>? = null) {
        val route = List(30) { RouteCoordinate(47.0 + it * 0.001, 12.0) }
        val hike = Hike(
            id = HikeId("ridge"),
            title = "Ridge",
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            dateEpochMillis = 0L,
            route = route
        )
        val repo = FakeHikeRepository(listOf(hike)).apply { routeEditGate = write }
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                editor = viewModel {
                    RouteEditViewModel(
                        rawHikeId = hike.id.value,
                        hikeRepository = repo,
                        userSettingsRepository = FakeUserSettingsRepository(),
                        trailWalkController = FakeTrailWalkController(),
                        routeStretchRouter = FakeRouteStretchRouter(),
                        mapClaimCoordinator = MapClaimCoordinator(),
                        routeEditOverlayState = RouteEditOverlayState(),
                        defaultDispatcher = Dispatchers.Main
                    )
                }
                RouteEditRoute(hikeId = hike.id, onBack = {}, onDone = {}, viewModel = editor)
            }
        }
        composeRule.waitUntil { ::editor.isInitialized && editor.uiState.value.profile != null }
    }
}
