package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackOption
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class GpxTrackChoiceSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w800dp-h400dp-land", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextScrollsFromHeadingToNotesWithBothActionsInSight() {
        var confirmed = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                GpxTrackChoiceSheet(
                    state = GpxTrackChoiceState(QUESTION, chosen = QUESTION.allTrackIndices),
                    distanceUnit = DistanceUnit.METRIC,
                    onToggleTrack = {},
                    onConfirm = { confirmed = true },
                    onCancel = {}
                )
            }
        }

        composeRule.onNodeWithText("thumsee-three-days.gpx").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_CANCEL).assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction())
            .performScrollToNode(hasTestTag(OpenHikesTestTags.GPX_TRACK_CHOICE_NOTE))
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_NOTE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT).assertIsDisplayed().performClick()
        assertThat(confirmed).isTrue()
    }

    @Test
    fun listsEachTrackTickedSaysWhatIsLeftOutAndImportsOnlyWithATick() {
        var state by mutableStateOf(GpxTrackChoiceState(QUESTION, chosen = QUESTION.allTrackIndices))
        var confirmed = false
        var cancelled = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                GpxTrackChoiceSheet(
                    state = state,
                    distanceUnit = DistanceUnit.METRIC,
                    onToggleTrack = { state = state.toggling(it) },
                    onConfirm = { confirmed = true },
                    onCancel = { cancelled = true }
                )
            }
        }

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT))
        composeRule.onNodeWithText("Thumsee Day 1").assertExists()
        composeRule.onNodeWithText("4.2 km · 312 points · Jul 1, 2026").assertExists()
        composeRule.onNodeWithText("1.5 km · 1 point").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.gpxTrackOption(0))
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_NOTE).assertTextEquals(
            "2 waypoints lie on none of these tracks and won’t be imported. " +
                "1 more place lies on these tracks but won’t be imported, because one file can bring only so many. " +
                "1 more place where a photo was taken lies on these tracks but won’t be imported, " +
                "because one file can bring only so many."
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT).assertTextEquals("Import 2 Hikes")

        composeRule.onNodeWithTag(OpenHikesTestTags.gpxTrackOption(0)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.gpxTrackOption(0)).assertIsOff()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_NOTE)
            .assertTextEquals("2 waypoints lie on none of these tracks and won’t be imported.")
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT).assertTextEquals("Import 1 Hike")

        composeRule.onNodeWithTag(OpenHikesTestTags.gpxTrackOption(1)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT).assertIsNotEnabled()

        composeRule.onNodeWithTag(OpenHikesTestTags.gpxTrackOption(1)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT).assertIsEnabled().performClick()
        assertThat(confirmed).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_CANCEL).performClick()
        assertThat(cancelled).isTrue()
    }

    private companion object {
        val QUESTION = GpxTrackChoiceQuestion(
            fileName = "thumsee-three-days.gpx",
            tracks = listOf(
                GpxTrackOption(
                    index = 0,
                    title = "Thumsee Day 1",
                    distanceMeters = 4_200.0,
                    pointCount = 312,
                    startTimeEpochMillis = 1_782_889_200_000L,
                    placeCount = 3,
                    photoCount = 2
                ),
                GpxTrackOption(
                    index = 1,
                    title = "thumsee-three-days, Track 2",
                    distanceMeters = 1_500.0,
                    pointCount = 1,
                    placeCount = 2,
                    photoCount = 1
                )
            ),
            waypointsOffTrack = 2,
            maxPlaces = 4,
            maxPhotos = 2
        )
    }
}
