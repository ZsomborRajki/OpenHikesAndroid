package app.openhikes.feature.places

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A place's name and note come back through the view model, and typing is faster than that. */
@RunWith(RobolectricTestRunner::class)
class PlaceFieldsTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val names = mutableListOf<String>()
    private val notes = mutableListOf<String>()

    @Test
    fun aNewPlaceTypedFasterThanItComesBackKeepsEveryLetter() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                AddHikePlaceScreen(
                    uiState = AddHikePlaceUiState(name = ""),
                    coordinateProvider = { COORDINATE },
                    onNameChange = { names += it },
                    onSymbolChange = {},
                    onNoteChange = { notes += it },
                    onAdd = {},
                    onCancel = {},
                    onDismissSaveRefusal = {}
                )
            }
        }

        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME, "Boathouse", names)
        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_ADDER_NOTE, "Closed in winter", notes)
    }

    @Test
    fun anEditedPlaceTypedFasterThanItComesBackKeepsEveryLetter() {
        val place = TrailPoint(
            id = "own-1",
            hikeId = HikeId("h1"),
            coordinate = COORDINATE,
            name = "",
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            note = ""
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = HikePlaceDetailUiState(
                        row = TrailPlaceRow(place = place),
                        isLoaded = true,
                        isEditing = true
                    ),
                    onBack = {},
                    onShowOnMap = {},
                    onShare = {},
                    onStartEdit = {},
                    onEditNameChange = { names += it },
                    onEditSymbolChange = {},
                    onEditNoteChange = { notes += it },
                    onSaveEdit = {},
                    onCancelEdit = {},
                    onRequestRemove = {},
                    onConfirmRemove = {},
                    onCancelRemove = {},
                    onDismissSaveRefusal = {},
                    onOpenUrl = {}
                )
            }
        }

        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD, "Boathouse", names)
        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD, "Closed in winter", notes)
    }

    private fun assertKeepsEveryLetter(fieldTag: String, text: String, told: List<String>) {
        val field = composeRule.onNodeWithTag(fieldTag)
        text.forEach { letter -> field.performTextInput(letter.toString()) }

        field.assertTextContains(text)
        assertThat(told.last()).isEqualTo(text)
    }

    private companion object {
        val COORDINATE = GeoCoordinate(47.7185, 12.8318)
    }
}
