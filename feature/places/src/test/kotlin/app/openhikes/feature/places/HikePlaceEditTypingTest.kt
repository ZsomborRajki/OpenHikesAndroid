package app.openhikes.feature.places

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A key typed while editing a place changes one field, so the form and the screen around it stay still. */
@RunWith(RobolectricTestRunner::class)
class HikePlaceEditTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun typingTheNameRunsOnlyItsField() {
        startEditing()

        assertThat(composablesRunByTyping(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD))
            .containsExactly("HikePlaceNameField")
    }

    @Test
    fun typingTheNoteRunsOnlyItsField() {
        startEditing()

        assertThat(composablesRunByTyping(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD))
            .containsExactly("HikePlaceNoteField")
    }

    @Test
    fun bothTextsOpenAsStoredAndAreSavedAsTyped() {
        startEditing()
        assertFieldsShow(name = OWN_PLACE.name, note = OWN_PLACE.note)

        replaceBothTexts()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_SAVE).performClick()
        composeRule.waitForIdle()

        assertPlaceShows(name = NEW_NAME, note = NEW_NOTE)
    }

    @Test
    fun cancelledTextsAreDropped() {
        startEditing()
        replaceBothTexts()
        composeRule.onNodeWithContentDescription("Cancel").performClick()
        composeRule.waitForIdle()

        assertPlaceShows(name = OWN_PLACE.name, note = OWN_PLACE.note)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).performClick()
        composeRule.waitForIdle()
        assertFieldsShow(name = OWN_PLACE.name, note = OWN_PLACE.note)
    }

    private fun replaceBothTexts() {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).performTextReplacement(NEW_NAME)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD).performTextReplacement(NEW_NOTE)
        composeRule.waitForIdle()
        assertFieldsShow(name = NEW_NAME, note = NEW_NOTE)
    }

    private fun assertFieldsShow(name: String, note: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).assertTextContains(name)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD).assertTextContains(note)
    }

    private fun assertPlaceShows(name: String, note: String) {
        composeRule.onNode(hasTestTag(OpenHikesTestTags.HIKE_PLACE_TITLE) and hasText(name)).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE).assertTextContains(note)
    }

    private fun composablesRunByTyping(fieldTag: String): Set<String> {
        composeRule.onNodeWithTag(fieldTag).performClick()
        composeRule.waitForIdle()
        val runs = ComposableRunWatch.open(PLACES_PACKAGE).use { watch ->
            composeRule.onNodeWithTag(fieldTag).performTextInput(TYPED)
            composeRule.waitForIdle()
            watch.runs
        }
        composeRule.onNodeWithTag(fieldTag).assertTextContains(TYPED, substring = true)
        return runs.map { run -> run.removePrefix(PLACES_PACKAGE).substringBefore(" (").substringBefore('.') }.toSet()
    }

    private fun startEditing() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailRoute(
                    hikeId = HIKE_ID,
                    placeId = OWN_PLACE.id,
                    onBack = {},
                    onOpenPlace = {},
                    onCollapseSheet = {},
                    viewModel = viewModel { hikePlaceDetailViewModel(HIKE_ID, OWN_PLACE, Dispatchers.Main) }
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).performClick()
        composeRule.waitForIdle()
    }

    private companion object {
        const val PLACES_PACKAGE = "app.openhikes.feature.places."
        const val TYPED = "z"
        const val NEW_NAME = "North Boathouse"
        const val NEW_NOTE = "Open in summer"
        val HIKE_ID = HikeId("h-edit")
        val OWN_PLACE = TrailPoint(
            id = "p-own",
            hikeId = HIKE_ID,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Boathouse",
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            note = "Rowing boats in summer"
        )
    }
}
