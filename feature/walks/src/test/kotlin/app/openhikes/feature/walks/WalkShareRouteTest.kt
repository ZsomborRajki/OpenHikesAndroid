package app.openhikes.feature.walks

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class WalkShareRouteTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shareFailureSurfacesErrorAllowsRetryWithoutLosingCardAndRecreationDoesNotReopenChooser() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("h-share-route")
            val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-share-route")
            val exporter = FakeWalkShareExporter()
            val viewModel = mainDispatcherRule.createWalkShareViewModel(
                hikeId = hikeId,
                walkId = "w-share-route",
                repo = repo,
                settingsRepo = FakeUserSettingsRepository(),
                exporter = exporter
            )

            var nextOpenResult = false
            val launched = mutableListOf<Pair<PreparedSharePhoto, String>>()
            var hostKey by mutableStateOf(0)

            composeRule.setContent {
                OpenHikesTheme(dynamicColor = false) {
                    androidx.compose.runtime.key(hostKey) {
                        WalkShareRoute(
                            hikeId = hikeId,
                            walkId = "w-share-route",
                            onClose = {},
                            viewModel = viewModel,
                            openShareSheet = { _, prepared, chooserTitle ->
                                launched += prepared to chooserTitle
                                nextOpenResult
                            }
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            viewModel.onAction(WalkShareAction.ToggleStat(WalkShareStat.SPEED))
            advanceUntilIdle()
            composeRule.waitForIdle()

            // First attempt: missing/denied chooser or refused file returns false.
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(launched).hasSize(1)
            assertThat(launched[0].first.displayName).isEqualTo("Ridge Loop-2027-01-15.jpeg")
            assertThat(launched[0].first.mimeType).isEqualTo("image/jpeg")
            assertThat(viewModel.uiState.value.pendingSharePhoto).isNull()
            assertThat(viewModel.uiState.value.layout.shownStats).doesNotContain(WalkShareStat.SPEED)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertIsDisplayed()

            // Recreating while error is shown does not open a second chooser.
            hostKey = 1
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(launched).hasSize(1)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertIsDisplayed()

            // Dismiss error and retry; chooser opens (and user closing it is not an error).
            composeRule.onNodeWithText("OK").performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertDoesNotExist()

            nextOpenResult = true
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(launched).hasSize(2)
            assertThat(viewModel.uiState.value.pendingSharePhoto).isNull()
            assertThat(viewModel.uiState.value.exportFailed).isFalse()
            assertThat(viewModel.uiState.value.layout.shownStats).doesNotContain(WalkShareStat.SPEED)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertDoesNotExist()

            // Recreating after a successful share does not open a second chooser.
            hostKey = 2
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(launched).hasSize(2)
        }
}
