package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.LiveRegionReadings
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What TalkBack is given from the hike page's banner about an action that failed or was done. */
@RunWith(RobolectricTestRunner::class)
class HikeDetailStatusBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var uiState by mutableStateOf(HikeDetailUiState(hikeId = HikeId("h1"), isLoaded = true))

    @Test
    fun aFailedActionIsReadOutOnceAndAgainWhenItFailsAgain() {
        val readings = LiveRegionReadings(composeRule)
        setScreen()
        composeRule.onAllNodes(isLiveRegion).assertCountEquals(0)
        assertThat(readings.next()).isEmpty()

        uiState = uiState.copy(actionError = HikeDetailError.RENAME_FAILED, failureCount = 1)
        val message = composeRule.onNodeWithText(SAVE_FAILED).assert(isLiveRegion).fetchSemanticsNode().id
        assertThat(readings.next()).containsExactly(SAVE_FAILED)

        // Another banner under it and a dialog over it: nothing about the error has changed.
        uiState = uiState.copy(failedControlSaves = mapOf(HikeControl.PLACE_PINS to 3L))
        uiState = uiState.copy(titleDraft = "Sunny Loop", showDeleteDialog = true)
        assertThat(readings.next()).doesNotContain(SAVE_FAILED)

        uiState = uiState.copy(showDeleteDialog = false, failureCount = 2)
        assertThat(readings.next()).containsExactly(SAVE_FAILED)
        // Still the same node, so TalkBack's focus stays on it.
        assertThat(composeRule.onNodeWithText(SAVE_FAILED).fetchSemanticsNode().id).isEqualTo(message)

        uiState = uiState.copy(actionError = null, failedControlSaves = emptyMap())
        assertThat(readings.next()).isEmpty()
        composeRule.onNodeWithText(SAVE_FAILED).assertDoesNotExist()
    }

    @Test
    fun everyKindOfFailureAndAFinishedExportAreReadOut() {
        val readings = LiveRegionReadings(composeRule)
        setScreen()

        HikeDetailError.entries.forEachIndexed { index, error ->
            uiState = uiState.copy(actionError = error, failureCount = index + 1)
            assertThat(readings.next()).hasSize(1)
        }

        uiState = uiState.copy(actionError = null, exportSuccess = true)
        assertThat(readings.next()).hasSize(1)
    }

    private fun setScreen() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState,
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = {},
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {}
                )
            }
        }
    }

    private companion object {
        const val SAVE_FAILED = "Couldn’t save your changes. Please try again."
        val isLiveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    }
}
