package app.openhikes.feature.walks

import app.cash.turbine.test
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStep
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the share card keeps of a box moved by TalkBack's actions rather than a finger. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WalkShareAccessibilityStepTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val canvasSize = WalkShareSize(width = 360.0, height = 640.0)
    private val boxSize = WalkShareSize(width = 100.0, height = 60.0)

    @Test
    fun anAccessibilityStepKeepsABoxAgainstTheMarginItDidNotLeave() = runTest {
        val hikeId = HikeId("h-step")
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-step",
            seedWalkShareRepository(hikeId = hikeId, walkId = "w-step"),
            FakeUserSettingsRepository(),
            FakeWalkShareExporter()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(WalkShareAction.SetCanvasSize(canvasSize))
            viewModel.onAction(WalkShareAction.PlaceWidget(WalkShareWidget.STATS, WalkSharePoint(0.0, 1.0)))
            viewModel.onAction(WalkShareAction.StepWidget(WalkShareWidget.STATS, WalkShareStep.UP, boxSize))
            advanceUntilIdle()
            val raised = expectMostRecentItem().layout.stats.center
            assertThat(raised.x).isEqualTo(0.0)
            assertThat(raised.y).isLessThan(1.0)

            viewModel.onAction(WalkShareAction.StepWidget(WalkShareWidget.STATS, WalkShareStep.DOWN, boxSize))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().layout.stats.center).isEqualTo(WalkSharePoint(0.0, 1.0))
            cancelAndIgnoreRemainingEvents()
        }
    }
}
