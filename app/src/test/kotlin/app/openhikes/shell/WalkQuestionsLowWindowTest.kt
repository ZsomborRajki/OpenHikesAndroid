package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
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
import app.openhikes.R
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.OffTrailQuestion
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.textLayout
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The questions about a walk are read to their end on a phone held sideways, at the largest text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: the words have to outgrow the window.
class WalkQuestionsLowWindowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class Case(val title: Int, val body: Int, val dialog: @Composable () -> Unit)

    private val cases = listOf(
        Case(R.string.walk_recording_confirm_title, R.string.walk_recording_confirm_body) {
            EndWalkForRecordingDialog(TRAIL, onConfirm = {}, onDismiss = {})
        },
        Case(R.string.walk_recording_refused_title, R.string.walk_recording_refused_body) {
            EndWalkForRecordingRefusedDialog(onRetry = {}, onKeepFollowing = {})
        },
        Case(R.string.walk_off_trail_title, R.string.walk_off_trail_body) { OffTrail(handOffFailed = false) },
        Case(R.string.walk_off_trail_title, R.string.walk_off_trail_failed_body) { OffTrail(handOffFailed = true) }
    )

    @Test
    @Config(sdk = [36], qualifiers = "el-w800dp-h400dp-land", fontScale = 2f)
    fun everyQuestionIsReadToItsEndInGreek() = assertEveryQuestionIsReadToItsEnd()

    @Test
    @Config(sdk = [36], qualifiers = "fr-w800dp-h400dp-land", fontScale = 2f)
    fun everyQuestionIsReadToItsEndInFrench() = assertEveryQuestionIsReadToItsEnd()

    private fun assertEveryQuestionIsReadToItsEnd() {
        var shown by mutableStateOf(cases.first())
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) { key(shown) { shown.dialog() } }
        }
        for (case in cases) {
            shown = case
            composeRule.waitForIdle()
            val context = RuntimeEnvironment.getApplication()
            val body = composeRule.onNodeWithText(context.getString(case.body, TRAIL))
            for (text in listOf(composeRule.onNodeWithText(context.getString(case.title)), body)) {
                val layout = text.textLayout()
                assertWithMessage("cut off: ${layout.layoutInput.text}").that(layout.didOverflowHeight).isFalse()
            }

            val inDialog = hasAnyAncestor(isDialog())
            composeRule.onNode(inDialog and hasScrollAction())
                .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, PAST_THE_END_PX) }
            composeRule.waitForIdle()
            assertWithMessage("the end of: ${body.textLayout().layoutInput.text}")
                .that(body.assertIsDisplayed().getBoundsInRoot().bottom)
                .isEqualTo(body.getUnclippedBoundsInRoot().bottom)
            val buttons = composeRule.onAllNodes(inDialog and hasClickAction())
            repeat(buttons.fetchSemanticsNodes().size) { buttons[it].assertIsDisplayed() }
        }
    }

    @Composable
    private fun OffTrail(handOffFailed: Boolean) {
        OffTrailQuestionDialog(
            question = OffTrailQuestion(HikeId("h1"), TRAIL, handOffFailed = handOffFailed),
            onKeepFollowing = {},
            onRecordInstead = {}
        )
    }

    private companion object {
        const val TRAIL = "Königssee and the Eiskapelle from Schönau"
        const val PAST_THE_END_PX = 10_000f
    }
}
