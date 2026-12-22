package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The title comes back with the state of the whole hike page, and typing is faster than that. */
@RunWith(RobolectricTestRunner::class)
class HikeRenameTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aTitleTypedFasterThanItComesBackKeepsEveryLetter() {
        var answer by mutableStateOf(HIKE.title)
        var held = HIKE.title
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = HikeDetailUiState(
                        hikeId = HIKE.id,
                        hike = HIKE,
                        isLoaded = true,
                        isRenaming = true,
                        titleDraft = answer
                    ),
                    titleDraft = { answer.let { held } },
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = { held = it },
                    onCommitRename = {},
                    onCancelRename = {},
                    onRequestDelete = {},
                    onConfirmDelete = {},
                    onCancelDelete = {},
                    onWalkAction = {}
                )
            }
        }

        val field = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_TITLE_FIELD)
        " at Thumsee".forEachIndexed { index, letter ->
            field.performTextInput(letter.toString())
            answer = HIKE.title + " at Thumsee".take(index)
            composeRule.waitForIdle()
        }

        field.assertTextContains("Morning Hike at Thumsee")
        assertThat(held).isEqualTo("Morning Hike at Thumsee")
    }

    private companion object {
        val HIKE = Hike(
            id = HikeId("h1"),
            title = "Morning Hike",
            distanceMeters = 850.0,
            durationSeconds = 600.0,
            dateEpochMillis = 1_767_225_600_000L
        )
    }
}
