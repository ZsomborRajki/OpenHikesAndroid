package app.openhikes.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.ui.R
import app.openhikes.core.ui.format.HikeMetricsFormatter
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every question and notice here is read to its end on a phone held sideways, at the largest text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: the words have to outgrow the window.
class ActivityStopDialogsLowWindowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class Case(val body: Int, val dialog: @Composable () -> Unit)

    private val cases = listOf(
        Case(R.string.activity_stop_short_body) { RecordingStopConfirmDiscardDialog({}, {}) },
        Case(R.string.activity_stop_discard_confirm_body) { RecordingDiscardConfirmationDialog({}, {}) },
        Case(R.string.activity_walk_end_dialog_body) {
            WalkEndConfirmationDialog(DistanceUnit.METRIC, onConfirm = {}, onDismiss = {})
        },
        Case(R.string.activity_walk_end_refused_body) { WalkEndRefusedDialog({}) },
        Case(R.string.activity_walk_start_refused_body) { WalkStartRefusedDialog({}) },
        Case(R.string.activity_walk_pause_refused_body) { WalkPhaseRefusedDialog(TrailWalkPhase.PAUSED, {}) },
        Case(R.string.activity_walk_resume_refused_body) { WalkPhaseRefusedDialog(TrailWalkPhase.FOLLOWING, {}) },
        Case(R.string.activity_walk_location_unavailable_body) { WalkLocationUnavailableDialog({}) },
        Case(R.string.activity_walk_permission_precise_body) { WalkPermissionIssueDialog(true, {}) },
        Case(R.string.activity_walk_permission_denied_body) { WalkPermissionIssueDialog(false, {}) }
    )

    @Test
    @Config(qualifiers = "el-w800dp-h400dp-land", fontScale = 2f)
    fun everyDialogIsReadToItsEndInGreek() = assertEveryDialogIsReadToItsEnd()

    @Test
    @Config(qualifiers = "fr-w800dp-h400dp-land", fontScale = 2f)
    fun everyDialogIsReadToItsEndInFrench() = assertEveryDialogIsReadToItsEnd()

    private fun assertEveryDialogIsReadToItsEnd() {
        var shown by mutableStateOf(cases.first())
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) { key(shown) { shown.dialog() } }
        }
        for (case in cases) {
            shown = case
            composeRule.waitForIdle()
            val shortestWalk =
                HikeMetricsFormatter.formatDistance(TrailWalkPolicy.MINIMUM_COVERAGE_METERS, DistanceUnit.METRIC)
            val words = RuntimeEnvironment.getApplication().getString(case.body, shortestWalk)

            val inDialog = hasAnyAncestor(isDialog())
            for (text in composeRule.onAllNodes(inDialog and isText, useUnmergedTree = true).fetchSemanticsNodes()) {
                val layout = layoutOf(text)
                assertWithMessage("cut off: ${layout.layoutInput.text}").that(layout.didOverflowHeight).isFalse()
            }
            composeRule.onNode(inDialog and hasScrollAction())
                .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, PAST_THE_END_PX) }
            composeRule.waitForIdle()
            val body = composeRule.onNodeWithText(words).assertIsDisplayed()
            assertWithMessage("the end of: $words")
                .that(body.getBoundsInRoot().bottom)
                .isEqualTo(body.getUnclippedBoundsInRoot().bottom)
            val buttons = composeRule.onAllNodes(inDialog and hasClickAction())
            repeat(buttons.fetchSemanticsNodes().size) { buttons[it].assertIsDisplayed() }
        }
    }

    private fun layoutOf(text: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        text.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private companion object {
        const val PAST_THE_END_PX = 10_000f
        val isText = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
    }
}
