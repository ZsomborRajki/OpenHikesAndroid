package app.openhikes.feature.trailmaker

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The warning a save stops with says why, and offers every way on that there is. */
@RunWith(RobolectricTestRunner::class)
class TrailPathWarningDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val actions = mutableListOf<TrailMakerAction>()

    @Test
    fun aRefusedLegSaysWhyAndCanBeAskedForAgain() {
        show(TrailLegSnap.Refused(TrailLegOutage.OFFLINE))

        composeRule.onNodeWithText("This trail isn’t saved yet.").assertIsDisplayed()
        composeRule.onNodeWithText("Offline — couldn’t reach OpenStreetMap").assertIsDisplayed()
        for (tag in ALL_BUTTONS) composeRule.onNodeWithTag(tag).performClick()

        assertThat(actions).containsExactly(
            TrailMakerAction.SaveWithoutPath,
            TrailMakerAction.RetryPathsAndSave,
            TrailMakerAction.ShowLegsWithoutPath
        ).inOrder()
    }

    @Test
    fun aLegWithNoMappedPathOffersNoSecondTry() {
        show(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))

        composeRule.onNodeWithText("Part of it doesn’t follow a mapped path.").assertIsDisplayed()
        composeRule.onNodeWithText("No mapped path here").assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_RETRY).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SAVE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SHOW).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aSecondTapOnTheNameQuestionsSaveSavesNothing() {
        var uiState by mutableStateOf(TrailMakerUiState(showNameDialog = true))
        show { uiState }
        val nameSave = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).getBoundsInRoot()

        val retryable = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
        for (snap in listOf(retryable, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))) {
            uiState = TrailMakerUiState(savePathWarning = snap)
            composeRule.waitForIdle()
            composeRule.onNode(isDialog()).performTouchInput {
                val x = (nameSave.left + nameSave.right) / 2
                val y = (nameSave.top + nameSave.bottom) / 2
                click(Offset(x.toPx(), y.toPx()))
            }
            composeRule.waitForIdle()
        }

        assertThat(actions).doesNotContain(TrailMakerAction.SaveWithoutPath)
    }

    @Test
    fun backAndATapOutsideGoBackToTheDrawing() {
        show(TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))

        Espresso.pressBack()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).performTouchInput { click(Offset(OUTSIDE_TAP_PX, OUTSIDE_TAP_PX)) }
        composeRule.waitForIdle()

        assertThat(actions)
            .containsExactly(TrailMakerAction.DismissPathWarning, TrailMakerAction.DismissPathWarning)
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun everyWayOnIsInSightInALowWindowAtTheLargestFont() {
        RuntimeEnvironment.setFontScale(2f)
        show(TrailLegSnap.Refused(TrailLegOutage.OFFLINE))

        for (text in listOf("This trail isn’t saved yet.", "Part of it doesn’t follow a mapped path.")) {
            val words = composeRule.onNodeWithText(text).assertIsDisplayed()
            // Whole, not a line cut by the buttons under it.
            assertThat(words.getBoundsInRoot()).isEqualTo(words.getUnclippedBoundsInRoot())
        }
        for (tag in ALL_BUTTONS) {
            composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        }
        composeRule.onNodeWithText("Offline — couldn’t reach OpenStreetMap").performScrollTo().assertIsDisplayed()
    }

    private fun show(snap: TrailLegSnap) = show { TrailMakerUiState(savePathWarning = snap) }

    private fun show(uiState: () -> TrailMakerUiState) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = uiState(),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = { actions.add(it) }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val OUTSIDE_TAP_PX = 4f
        val ALL_BUTTONS = listOf(
            OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SAVE,
            OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_RETRY,
            OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SHOW
        )
    }
}
