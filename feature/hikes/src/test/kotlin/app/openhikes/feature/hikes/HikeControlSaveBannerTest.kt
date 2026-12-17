package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The hike sheet's notice that a switch did not save, and its way to try again. */
@RunWith(RobolectricTestRunner::class)
class HikeControlSaveBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun namesTheSwitchThatFailedOffersTryAgainAndIsReadOnceByTalkBack() {
        var uiState by mutableStateOf(
            HikeDetailUiState(hikeId = HikeId("h1"), failedControlSaves = setOf(HikeControl.FOLLOW_TRAIL))
        )
        var retries = 0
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
                    onCancelDelete = {},
                    onDismissMessages = { uiState = uiState.copy(actionError = null) },
                    onRetryControlSaves = { retries += 1 },
                    onDismissControlSaves = { uiState = uiState.copy(failedControlSaves = emptySet()) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_ERROR)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Text,
                    listOf(
                        AnnotatedString(
                            "Couldn’t save “Follow This Trail”. Check available storage and try again."
                        )
                    )
                )
            )
            .assert(
                hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            )
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_RETRY).performClick()
        assertThat(retries).isEqualTo(1)

        uiState = uiState.copy(failedControlSaves = setOf(HikeControl.JUNCTION_WARNINGS, HikeControl.PLACE_PINS))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_ERROR).assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.Text,
                listOf(AnnotatedString("Couldn’t save your changes. Please try again."))
            )
        )

        // Dismiss hides this banner alone: the rename error shown above it stays.
        uiState = uiState.copy(actionError = HikeDetailError.RENAME_FAILED)
        composeRule.onAllNodesWithText("Dismiss")[1].performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertIsDisplayed()
        assertThat(
            composeRule.onAllNodes(hasTestTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_ERROR)).fetchSemanticsNodes()
        ).isEmpty()
    }
}
