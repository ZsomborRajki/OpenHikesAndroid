package app.openhikes.feature.places

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RecordingAddPlaceScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val picked = mutableListOf<TrailPoint>()
    private val held = RecordingPlaceSuggestionItem(hut(1).place, distanceMeters = 12.0, isOnHike = true)
    private val offered = RecordingPlaceSuggestionItem(hut(2).place, distanceMeters = 40.0)

    @Test
    fun aSearchThatAnsweredWithNothingSaysNothingIsMappedHere() {
        show()

        composeRule.onNodeWithText(NOTHING_HERE).assertIsDisplayed()
    }

    @Test
    fun aSearchThatFailedSaysOnlyWhy() {
        show(outage = PlaceSearchOutage.DATA_SAVER)

        composeRule.onNodeWithText("Data Saver", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(NOTHING_HERE).assertDoesNotExist()
    }

    @Test
    fun aPlaceTheHikeHasIsMarkedForTalkBackAndCannotBeAddedAgain() {
        show(suggestions = listOf(held, offered))

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACE_ADDED)
            .assertTextContains(held.place.name)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On this hike"))
            .assertHasNoClickAction()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACE_SUGGESTION).performClick()
        assertThat(picked).containsExactly(offered.place)
    }

    @Test
    fun aSpotWhoseOnlyPlaceIsOnTheHikeDoesNotSayNothingIsMapped() {
        show(suggestions = listOf(held))

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACE_ADDED).assertIsDisplayed()
        composeRule.onNodeWithText(NOTHING_HERE).assertDoesNotExist()
    }

    private fun show(suggestions: List<RecordingPlaceSuggestionItem> = emptyList(), outage: PlaceSearchOutage? = null) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingAddPlaceScreen(
                    uiState = RecordingAddPlaceUiState(
                        coordinate = GeoCoordinate(47.70, 12.84),
                        canSearchMappedHere = true,
                        suggestions = suggestions,
                        outage = outage
                    ),
                    onBack = {},
                    onOpenPlacesNearby = {},
                    onPickSuggestion = { picked += it },
                    onAddOwnPlace = {},
                    onDismissSaveRefusal = {}
                )
            }
        }
    }

    private companion object {
        const val NOTHING_HERE = "Nothing mapped right here."
    }
}
