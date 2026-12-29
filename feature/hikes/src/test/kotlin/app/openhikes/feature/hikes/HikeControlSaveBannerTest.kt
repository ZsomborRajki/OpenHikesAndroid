package app.openhikes.feature.hikes

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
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
        val uiState = mutableStateOf(
            HikeDetailUiState(
                hikeId = HikeId("h1"),
                hikeGeneration = 7L,
                failedControlSaves = mapOf(HikeControl.FOLLOW_TRAIL to 2L)
            )
        )
        val actions = mutableListOf<HikeControlSaveAction>()
        setScreen(uiState) { actions += it }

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
        assertThat(actions).containsExactly(
            HikeControlSaveAction(HikeControlSaveButton.RETRY, mapOf(HikeControl.FOLLOW_TRAIL to 2L), 7L)
        )

        uiState.value = uiState.value.copy(
            hikeGeneration = 8L,
            failedControlSaves = mapOf(HikeControl.FOLLOW_TRAIL to 4L, HikeControl.PLACE_PINS to 3L)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_ERROR).assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.Text,
                listOf(AnnotatedString("Couldn’t save your changes. Please try again."))
            )
        )
        composeRule.onAllNodesWithText("Dismiss")[0].performClick()
        assertThat(actions.last()).isEqualTo(
            HikeControlSaveAction(HikeControlSaveButton.DISMISS, uiState.value.failedControlSaves, 8L)
        )
    }

    @Test
    fun dismissHidesThisBannerAloneAndLeavesOtherErrorsShowing() {
        val uiState = mutableStateOf(
            HikeDetailUiState(
                hikeId = HikeId("h1"),
                actionError = HikeDetailError.RENAME_FAILED,
                failedControlSaves = mapOf(HikeControl.PLACE_PINS to 3L)
            )
        )
        setScreen(uiState) { action ->
            if (action.button == HikeControlSaveButton.DISMISS) {
                uiState.value = uiState.value.copy(failedControlSaves = emptyMap())
            }
        }

        // The rename error's banner comes first, this one second.
        composeRule.onAllNodesWithText("Dismiss")[1].performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertIsDisplayed()
        assertThat(
            composeRule.onAllNodes(hasTestTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_ERROR)).fetchSemanticsNodes()
        ).isEmpty()
    }

    private fun setScreen(uiState: State<HikeDetailUiState>, onControlSaveAction: (HikeControlSaveAction) -> Unit) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = uiState.value,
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
                    onControlSaveAction = onControlSaveAction
                )
            }
        }
    }
}
