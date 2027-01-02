package app.openhikes.feature.places

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The credit of a place's photo at 200% text in a short window, where its links do not all fit at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w640dp-h320dp-land", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WikidataPhotoCreditDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val place = FakeWikidataPlaceSource.seededThumseeKopf()

    @Test
    fun theLastLinkOfTheCreditCanBeOpened() {
        val opened = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = HikePlaceDetailUiState(
                        row = TrailPlaceRow(place = SUMMIT),
                        wikidataPlace = place,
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
                    onOpenUrl = { opened += it }
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.WIKIDATA_PLACE_CREDIT).performScrollTo().performClick()

        composeRule.onNodeWithText("View on Wikimedia Commons")
            .assertIsNotDisplayed()
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertThat(opened).containsExactly(requireNotNull(place.photo).credit.license.sourceUrl)
        composeRule.onNodeWithText("Close").assertIsDisplayed()
    }

    private companion object {
        val SUMMIT = TrailPoint(
            id = "osm-1",
            hikeId = HikeId("h1"),
            coordinate = GeoCoordinate(47.7215, 12.841363),
            name = "Thumsee Kopf",
            osm = TrailPlaceOsm(
                elementType = "node",
                elementId = 9_100_004L,
                wikidata = FakeTrailPointSource.SEEDED_WIKIDATA_ITEM
            )
        )
    }
}
