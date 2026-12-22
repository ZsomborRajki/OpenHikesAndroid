package app.openhikes.feature.hikes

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
        val titles = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailScreen(
                    uiState = HikeDetailUiState(
                        hikeId = HIKE.id,
                        hike = HIKE,
                        isLoaded = true,
                        isRenaming = true
                    ),
                    scrubDistanceProvider = { 0.0 },
                    onScrubDistance = {},
                    onBack = {},
                    onZoomToRoute = {},
                    onShareAction = {},
                    onOpenRouteStyle = {},
                    onStartRename = {},
                    onTitleDraftChange = { titles += it },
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
        "Thumsee".forEach { letter -> field.performTextInput(letter.toString()) }

        field.assertTextContains("Thumsee")
        assertThat(titles.last()).isEqualTo("Thumsee")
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
