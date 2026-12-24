package app.openhikes.feature.trailmaker

import android.content.pm.ApplicationInfo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsNodeInteraction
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The warning a save stops with says why, and offers every way on that there is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: a button is as wide as its label.
class TrailPathWarningDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val actions = mutableListOf<TrailMakerAction>()
    private var layoutDirection = LayoutDirection.Ltr
    private val retryable = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)

    @Test
    fun aRefusedLegSaysWhyAndCanBeAskedForAgain() {
        show(retryable)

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
    fun saveAnywayIsNeverWhereTheNameQuestionsSaveWas() = assertSaveAnywayIsBesideTheNameQuestionsSave()

    @Test
    @Config(qualifiers = "w800dp-h1280dp")
    fun saveAnywayIsNeverWhereTheNameQuestionsSaveWasInAWideWindow() = assertSaveAnywayIsBesideTheNameQuestionsSave()

    /** Labels among the longest there are, in windows too narrow for both of them side by side. */
    @Test
    @Config(qualifiers = "fr-w360dp-h640dp")
    fun saveAnywayIsNeverWhereTheNameQuestionsSaveWasWithLongWords() = assertSaveAnywayIsBesideTheNameQuestionsSave()

    @Test
    @Config(qualifiers = "el-w320dp-h640dp")
    fun saveAnywayIsNeverWhereTheNameQuestionsSaveWasAtTheLargestFont() {
        RuntimeEnvironment.setFontScale(2f)
        assertSaveAnywayIsBesideTheNameQuestionsSave()
    }

    /** The app has no right-to-left language, and is mirrored all the same on a phone set to one. */
    @Test
    @Config(qualifiers = "w800dp-h1280dp")
    fun saveAnywayIsNeverWhereTheNameQuestionsSaveWasInAMirroredWindow() {
        layoutDirection = LayoutDirection.Rtl
        // As the app's manifest says; the window of a dialog is not mirrored without it.
        with(RuntimeEnvironment.getApplication().applicationInfo) { flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL }
        assertSaveAnywayIsBesideTheNameQuestionsSave()
    }

    @Test
    @Config(qualifiers = "el-w800dp-h1280dp")
    fun saveAnywayIsNeverWhereTheNameQuestionsSaveWasInAWideWindowAtTheLargestFont() {
        RuntimeEnvironment.setFontScale(2f)
        assertSaveAnywayIsBesideTheNameQuestionsSave()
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
    fun everythingCanBeReachedInALowWindowAtTheLargestFont() = assertEverythingCanBeReachedAtTheLargestFont()

    @Test
    @Config(qualifiers = "fr-w320dp-h240dp-land")
    fun everythingCanBeReachedInTheShortestWindowAtTheLargestFont() = assertEverythingCanBeReachedAtTheLargestFont()

    /**
     * Beside it, not only above or below it: the keyboard is up for the name question and lifts it,
     * so how high its Save stood says nothing of where a second tap lands on the warning.
     */
    private fun assertSaveAnywayIsBesideTheNameQuestionsSave() {
        var uiState by mutableStateOf(TrailMakerUiState(showNameDialog = true))
        show { uiState }
        val nameSave = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).getBoundsInRoot()

        for (snap in listOf(retryable, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))) {
            uiState = TrailMakerUiState(savePathWarning = snap)
            composeRule.waitForIdle()
            val saveAnyway = composeRule
                .onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SAVE)
                .assertIsDisplayed()
                .getBoundsInRoot()
            val isBeside = when (layoutDirection) {
                LayoutDirection.Ltr -> saveAnyway.right <= nameSave.left
                LayoutDirection.Rtl -> saveAnyway.left >= nameSave.right
            }
            assertWithMessage("$snap: Save Anyway at $saveAnyway, Save at $nameSave").that(isBeside).isTrue()
        }
    }

    private fun assertEverythingCanBeReachedAtTheLargestFont() {
        RuntimeEnvironment.setFontScale(2f)
        show(retryable)

        val words = listOf(R.string.trail_path_warning_message, R.string.trail_notice_offline)
        for (text in words) {
            composeRule.onNodeWithText(RuntimeEnvironment.getApplication().getString(text))
                .performScrollTo()
                .assertIsWhole()
        }
        for (tag in ALL_BUTTONS) {
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsWhole().assertHeightIsAtLeast(48.dp)
        }
    }

    /** In sight as a whole, not cut by the edge of the window or by what is under it. */
    private fun SemanticsNodeInteraction.assertIsWhole(): SemanticsNodeInteraction {
        assertIsDisplayed()
        assertThat(getBoundsInRoot()).isEqualTo(getUnclippedBoundsInRoot())
        return this
    }

    private fun show(snap: TrailLegSnap) = show { TrailMakerUiState(savePathWarning = snap) }

    private fun show(uiState: () -> TrailMakerUiState) {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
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
