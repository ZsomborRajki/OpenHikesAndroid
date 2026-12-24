package app.openhikes.feature.places

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceAnchor
import app.openhikes.core.model.TrailPlaceFact
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.android.assertLibraryNoticeScrollsToItsEnd
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class HikePlaceDetailScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aPlaceOfAHikeThatCouldNotBeOpenedSaysSo() {
        showUnavailable()

        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithText("Place not found.").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h240dp", fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text of its real size.
    fun aPlaceOfAHikeThatCouldNotBeOpenedSaysSoToTheEndInALowWindow() {
        showUnavailable()

        composeRule.assertLibraryNoticeScrollsToItsEnd()
    }

    private fun showUnavailable() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = HikePlaceDetailUiState(isLoaded = true, isLibraryUnavailable = true),
                    onBack = {},
                    onShowOnMap = {},
                    onShare = {},
                    onStartEdit = {},
                    onEditNameChange = {},
                    onEditSymbolChange = {},
                    onEditNoteChange = {},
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
    }

    @Test
    fun ownPlaceShowsEditNoteAndRemoveWhileOmittingOsmLink() {
        var editClicked = false
        var removeClicked = false
        val ownRow = TrailPlaceRow(
            place = TrailPoint(
                id = "own-1",
                hikeId = HikeId("h1"),
                coordinate = GeoCoordinate(47.7185, 12.8318),
                name = "Boathouse",
                symbol = TrailPlaceSymbol.SHELTER.rawValue,
                note = "Rowing boats in summer"
            ),
            anchor = TrailPlaceAnchor(distanceAlongRouteMeters = 250.0, offRouteMeters = 5.0)
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = HikePlaceDetailUiState(row = ownRow, isLoaded = true),
                    onBack = {},
                    onShowOnMap = {},
                    onShare = {},
                    onStartEdit = { editClicked = true },
                    onEditNameChange = {},
                    onEditSymbolChange = {},
                    onEditNoteChange = {},
                    onSaveEdit = {},
                    onCancelEdit = {},
                    onRequestRemove = { removeClicked = true },
                    onConfirmRemove = {},
                    onCancelRemove = {},
                    onDismissSaveRefusal = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_TITLE).assertIsDisplayed()
        composeRule.onNodeWithText("Boathouse").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_OSM_LINK).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).performClick()
        assertThat(editClicked).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_REMOVE).performScrollTo().performClick()
        assertThat(removeClicked).isTrue()
    }

    @Test
    fun editingUsesTheSharedHeaderWhoseArrowAndSystemBackBothCancelTheEdit() {
        var cancelCount = 0
        var saveCount = 0
        var backCount = 0
        val ownRow = TrailPlaceRow(
            place = TrailPoint(
                id = "own-1",
                hikeId = HikeId("h1"),
                coordinate = GeoCoordinate(47.7185, 12.8318),
                name = "Boathouse",
                symbol = TrailPlaceSymbol.SHELTER.rawValue
            ),
            anchor = TrailPlaceAnchor(distanceAlongRouteMeters = 250.0, offRouteMeters = 5.0)
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = HikePlaceDetailUiState(row = ownRow, isLoaded = true, isEditing = true),
                    onBack = { backCount++ },
                    onShowOnMap = {},
                    onShare = {},
                    onStartEdit = {},
                    onEditNameChange = {},
                    onEditSymbolChange = {},
                    onEditNoteChange = {},
                    onSaveEdit = { saveCount++ },
                    onCancelEdit = { cancelCount++ },
                    onRequestRemove = {},
                    onConfirmRemove = {},
                    onCancelRemove = {},
                    onDismissSaveRefusal = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithText("Edit Place").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT_CANCEL, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Cancel").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_SAVE).performClick()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }

        composeRule.runOnIdle {
            assertThat(cancelCount).isEqualTo(2)
            assertThat(saveCount).isEqualTo(1)
            assertThat(backCount).isEqualTo(0)
        }
    }

    @Test
    fun osmPlaceWithWikidataHidesEditShowsOsmLinkWikipediaAndPhotoCredit() {
        val openedUrls = mutableListOf<String>()
        val osmRow = TrailPlaceRow(
            place = TrailPoint(
                id = "osm-1",
                hikeId = HikeId("h1"),
                coordinate = GeoCoordinate(47.7215, 12.841363),
                name = "Thumsee Kopf",
                symbol = TrailPlaceSymbol.SUMMIT.rawValue,
                osm = TrailPlaceOsm(
                    elementType = "node",
                    elementId = 9_100_004L,
                    facts = listOf(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "712")),
                    wikidata = FakeTrailPointSource.SEEDED_WIKIDATA_ITEM
                )
            ),
            anchor = TrailPlaceAnchor(distanceAlongRouteMeters = 900.0, offRouteMeters = 420.0)
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = HikePlaceDetailUiState(
                        row = osmRow,
                        wikidataPlace = FakeWikidataPlaceSource.seededThumseeKopf(),
                        isLoaded = true
                    ),
                    onBack = {},
                    onShowOnMap = {},
                    onShare = {},
                    onStartEdit = {},
                    onEditNameChange = {},
                    onEditSymbolChange = {},
                    onEditNoteChange = {},
                    onSaveEdit = {},
                    onCancelEdit = {},
                    onRequestRemove = {},
                    onConfirmRemove = {},
                    onCancelRemove = {},
                    onDismissSaveRefusal = {},
                    onOpenUrl = { openedUrls.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WIKIDATA_PLACE_EXTRACT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WIKIDATA_PLACE_CREDIT).performScrollTo().performClick()
        composeRule.onNodeWithText("Author: ${FakeWikidataPlaceSource.SEEDED_AUTHOR}").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        composeRule.onNodeWithTag(OpenHikesTestTags.WIKIDATA_PLACE_TEXT_LICENSE).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_OSM_LINK).performScrollTo().performClick()
        assertThat(openedUrls).contains("https://www.openstreetmap.org/node/9100004")
    }

    @Test
    fun placeNotFoundWaitsUntilTheHikeIsRead() {
        var uiState by mutableStateOf(HikePlaceDetailUiState())
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = uiState,
                    onBack = {},
                    onShowOnMap = {},
                    onShare = {},
                    onStartEdit = {},
                    onEditNameChange = {},
                    onEditSymbolChange = {},
                    onEditNoteChange = {},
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

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_SCREEN).assertExists()
        composeRule.onNodeWithText("Place not found.").assertDoesNotExist()

        uiState = HikePlaceDetailUiState(isLoaded = true)
        composeRule.onNodeWithText("Place not found.").assertIsDisplayed()
    }
}
