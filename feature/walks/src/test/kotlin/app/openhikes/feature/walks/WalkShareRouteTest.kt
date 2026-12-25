package app.openhikes.feature.walks

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var hostKey by mutableStateOf(0)

    @Test
    fun closingAnOpenedChooserIsNotAnErrorAndShareCanBeTappedAgain() = runTest(mainDispatcherRule.testDispatcher) {
        val viewModel = walkShareViewModel("h-share-cancel", "w-share-cancel")
        val launched = mutableListOf<PreparedSharePhoto>()
        host(viewModel) { context, prepared, chooserTitle ->
            launched += prepared
            val send = Intent(Intent.ACTION_SEND).setType(prepared.mimeType)
            context.startActivity(Intent.createChooser(send, chooserTitle))
            true
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).performClick()
        settle()
        val chooser = shadowOf(composeRule.activity).nextStartedActivity
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(launched).hasSize(1)

        // The chooser covers the editor, then the hiker closes it without picking an app.
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        settle()

        assertThat(launched).hasSize(1)
        assertThat(shadowOf(composeRule.activity).nextStartedActivity).isNull()
        assertThat(viewModel.uiState.value.exportFailed).isFalse()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertDoesNotExist()

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).performClick()
        settle()
        assertThat(launched).hasSize(2)
        assertThat(shadowOf(composeRule.activity).nextStartedActivity.action).isEqualTo(Intent.ACTION_CHOOSER)
    }

    @Test
    fun shareFailureSurfacesErrorAllowsRetryWithoutLosingCardAndRecreationDoesNotReopenChooser() =
        runTest(mainDispatcherRule.testDispatcher) {
            val viewModel = walkShareViewModel("h-share-route", "w-share-route")
            var nextOpenResult = false
            val launched = mutableListOf<Pair<PreparedSharePhoto, String>>()
            host(viewModel) { _, prepared, chooserTitle ->
                launched += prepared to chooserTitle
                nextOpenResult
            }
            viewModel.onAction(WalkShareAction.ToggleStat(WalkShareStat.SPEED))
            settle()

            // First attempt: missing/denied chooser or refused file returns false.
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(launched).hasSize(1)

            // Recreated before the ViewModel's projection catches up: it still shows the card as
            // pending, yet the new route opens no second chooser.
            assertThat(viewModel.uiState.value.pendingSharePhoto).isNotNull()
            hostKey = 1
            composeRule.waitForIdle()
            assertThat(launched).hasSize(1)
            settle()

            assertThat(launched).hasSize(1)
            assertThat(launched[0].first.displayName).isEqualTo("Ridge Loop-2027-01-15.jpeg")
            assertThat(launched[0].first.mimeType).isEqualTo("image/jpeg")
            assertThat(viewModel.uiState.value.pendingSharePhoto).isNull()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertIsDisplayed()

            // Recreating while error is shown does not open a second chooser.
            hostKey = 2
            settle()
            assertThat(launched).hasSize(1)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertIsDisplayed()

            // Dismiss the error and retry with the same edited card.
            composeRule.onNodeWithText("OK").performClick()
            settle()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertDoesNotExist()
            nextOpenResult = true
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).performClick()
            settle()

            assertThat(launched).hasSize(2)
            assertThat(viewModel.uiState.value.exportFailed).isFalse()
            assertThat(viewModel.uiState.value.layout.shownStats).doesNotContain(WalkShareStat.SPEED)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG).assertDoesNotExist()

            // Recreating after a successful share does not open a second chooser.
            hostKey = 3
            settle()
            assertThat(launched).hasSize(2)
        }

    @Test
    fun aPhotoPickerThatDoesNotOpenIsSaidAndTheCardStays() = runTest(mainDispatcherRule.testDispatcher) {
        shadowOf(composeRule.activity.application).checkActivities(true)
        val viewModel = walkShareViewModel("h-share-no-picker", "w-share-no-picker")
        host(viewModel) { _, _, _ -> true }

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LIBRARY).performClick()
        settle()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LOAD_ERROR_DIALOG).assertIsDisplayed()

        composeRule.onNodeWithText("OK").performClick()
        settle()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LOAD_ERROR_DIALOG).assertDoesNotExist()
        assertThat(viewModel.uiState.value.canShare).isTrue()
    }

    private fun walkShareViewModel(rawHikeId: String, walkId: String): WalkShareViewModel {
        val hikeId = HikeId(rawHikeId)
        return mainDispatcherRule.createWalkShareViewModel(
            hikeId = hikeId,
            walkId = walkId,
            repo = seedWalkShareRepository(hikeId = hikeId, walkId = walkId),
            settingsRepo = FakeUserSettingsRepository(),
            exporter = FakeWalkShareExporter()
        )
    }

    private fun TestScope.host(
        viewModel: WalkShareViewModel,
        openShareSheet: (Context, PreparedSharePhoto, String) -> Boolean
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                key(hostKey) {
                    // The route's ids only key a ViewModel it creates itself; this one is passed in.
                    WalkShareRoute(
                        hikeId = HikeId("h-hosted"),
                        walkId = "w-hosted",
                        onClose = {},
                        viewModel = viewModel,
                        openShareSheet = openShareSheet
                    )
                }
            }
        }
        settle()
    }

    private fun TestScope.settle() {
        composeRule.waitForIdle()
        advanceUntilIdle()
        composeRule.waitForIdle()
        advanceUntilIdle()
        composeRule.waitForIdle()
    }
}
