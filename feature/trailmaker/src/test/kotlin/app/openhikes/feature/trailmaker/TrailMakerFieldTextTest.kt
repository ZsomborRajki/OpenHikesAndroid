package app.openhikes.feature.trailmaker

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Trail Maker's fields keep every letter typed faster than the view model's state comes back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerFieldTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** What the screen was sent back so far. The view model itself holds [reportedText] at once. */
    private var returnedText by mutableStateOf("")
    private var reportedText = ""

    @Test
    fun theStopSearchKeepsLettersTypedBeforeItsStateComesBack() {
        show {
            TrailStopSearchOverlay(
                stopSearch = {
                    TrailStopSearchUiState(
                        TrailStopSearchTarget.Open(TrailStopRole.Start),
                        query = returnedText.let {
                            reportedText
                        }
                    )
                },
                onAction = { action -> if (action is TrailMakerAction.UpdateSearchQuery) reportedText = action.query }
            )
        }

        typeAheadOfTheState(OpenHikesTestTags.TRAIL_STOP_SEARCH_FIELD)
    }

    @Test
    fun theTrailNameKeepsLettersTypedBeforeItsStateComesBack() {
        show {
            TrailMakerDialogs(
                uiState = TrailMakerUiState(showNameDialog = true),
                nameDraft = { returnedText.let { reportedText } },
                onBack = {},
                onDiscardTrail = {},
                onKeepForLater = {},
                onConfirmSave = {},
                onRetryClose = {},
                onAction = { action -> if (action is TrailMakerAction.UpdateNameDraft) reportedText = action.value }
            )
        }

        typeAheadOfTheState(OpenHikesTestTags.TRAIL_DRAFT_NAME)
    }

    private fun typeAheadOfTheState(fieldTag: String) {
        val field = composeRule.onNodeWithTag(fieldTag)
        TYPED.forEachIndexed { index, letter ->
            field.performTextInput(letter.toString())
            composeRule.waitForIdle()
            // The state is always one letter behind the field.
            returnedText = TYPED.take(index)
            composeRule.waitForIdle()
        }

        field.assertTextContains(TYPED)
        assertThat(reportedText).isEqualTo(TYPED)
    }

    private fun show(content: @Composable () -> Unit) {
        composeRule.setContent { OpenHikesTheme(dynamicColor = false) { content() } }
        composeRule.waitForIdle()
    }

    private companion object {
        const val TYPED = "Kirchberg"
    }
}
