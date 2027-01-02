package app.openhikes.feature.places

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import com.android.tools.screenshot.PreviewTest

private val RecordingHikeId = HikeId("preview-recording")
private val RecordingSpot = GeoCoordinate(latitude = 47.719219, longitude = 12.830877)

private fun suggestion(id: String, name: String, symbol: TrailPlaceSymbol, meters: Double) =
    RecordingPlaceSuggestionItem(
        place = TrailPoint(
            id = id,
            hikeId = RecordingHikeId,
            coordinate = RecordingSpot,
            name = name,
            symbol = symbol.rawValue
        ),
        distanceMeters = meters
    )

private val SampleSuggestions = listOf(
    suggestion("preview-bench", "Lakeshore Bench", TrailPlaceSymbol.VIEWPOINT, 12.0),
    suggestion("preview-spring", "Thumsee Spring", TrailPlaceSymbol.WATER, 48.0),
    suggestion("preview-hut", "Seehaus Hut", TrailPlaceSymbol.SHELTER, 140.0)
)

/** The hut the hiker stands at is on the hike; the spring beside it can still be added. */
private val SuggestionsWithHutOnHike = listOf(
    suggestion("preview-hut-here", "Seehaus Hut", TrailPlaceSymbol.SHELTER, 12.0).copy(isOnHike = true),
    suggestion("preview-spring-here", "Thumsee Spring", TrailPlaceSymbol.WATER, 48.0)
)

/** Names long enough to take several lines in each row at 200%, all of them shown whole. */
private val LongSuggestions = listOf(
    suggestion(
        "preview-long-spring",
        "Brunnen am Wanderparkplatz Thumsee unterhalb des Ristfeuchthorns",
        TrailPlaceSymbol.WATER,
        18.0
    ),
    suggestion(
        "preview-long-view",
        "Aussichtspunkt über dem Thumsee und dem Saalachtal",
        TrailPlaceSymbol.VIEWPOINT,
        95.0
    )
)

/** A fix in hand and places OpenStreetMap maps right where the hiker stands. */
@PreviewTest
@Preview(name = "Recording Add Place Suggestions Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RecordingAddPlaceSuggestionsLightPreview() {
    RecordingAddPlacePreview(
        darkTheme = false,
        uiState = searchableState(suggestions = SampleSuggestions)
    )
}

/** A mapped place the hike has is listed with its mark. */
@PreviewTest
@Preview(name = "Recording Add Place On Hike Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RecordingAddPlaceOnHikeLightPreview() {
    RecordingAddPlacePreview(
        darkTheme = false,
        uiState = searchableState(suggestions = SuggestionsWithHutOnHike)
    )
}

/** Still asking OpenStreetMap, with nothing cached on this device for the spot. */
@PreviewTest
@Preview(name = "Recording Add Place Looking Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RecordingAddPlaceLookingDarkPreview() {
    RecordingAddPlacePreview(darkTheme = true, uiState = searchableState(isSearching = true))
}

/** OpenStreetMap answered with nothing here, on a first recording that still shows the Places Nearby tip. */
@PreviewTest
@Preview(name = "Recording Add Place Nothing Mapped Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RecordingAddPlaceNothingMappedLightPreview() {
    RecordingAddPlacePreview(
        darkTheme = false,
        uiState = searchableState().copy(showPlacesNearbyTip = true)
    )
}

/** The search failed offline and this device holds nothing for the spot. */
@PreviewTest
@Preview(name = "Recording Add Place Search Failed Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RecordingAddPlaceSearchFailedDarkPreview() {
    RecordingAddPlacePreview(
        darkTheme = true,
        uiState = searchableState(outage = PlaceSearchOutage.OFFLINE)
    )
}

/** Offline, but places this device already holds for the spot stay offered above the outage line. */
@PreviewTest
@Preview(name = "Recording Add Place Offline Cached Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RecordingAddPlaceOfflineCachedDarkPreview() {
    RecordingAddPlacePreview(
        darkTheme = true,
        uiState = searchableState(suggestions = SampleSuggestions, outage = PlaceSearchOutage.OFFLINE)
    )
}

/** No fix yet: nothing can be marked where the hiker stands, but Places Nearby still searches the map. */
@PreviewTest
@Preview(name = "Recording Add Place No Location Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RecordingAddPlaceNoLocationDarkPreview() {
    RecordingAddPlacePreview(
        darkTheme = true,
        uiState = RecordingAddPlaceUiState(coordinate = null, canFindNearby = true)
    )
}

@PreviewTest
@Preview(
    name = "Recording Add Place Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun RecordingAddPlaceLargeFontPreview() {
    RecordingAddPlacePreview(
        darkTheme = false,
        uiState = searchableState(suggestions = LongSuggestions)
    )
}

private fun searchableState(
    suggestions: List<RecordingPlaceSuggestionItem> = emptyList(),
    isSearching: Boolean = false,
    outage: PlaceSearchOutage? = null
) = RecordingAddPlaceUiState(
    coordinate = RecordingSpot,
    canFindNearby = true,
    canSearchMappedHere = true,
    isSearching = isSearching,
    suggestions = suggestions,
    outage = outage
)

@Composable
private fun RecordingAddPlacePreview(darkTheme: Boolean, uiState: RecordingAddPlaceUiState) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            RecordingAddPlaceScreen(
                uiState = uiState,
                onBack = {},
                onOpenPlacesNearby = {},
                onPickSuggestion = {},
                onAddOwnPlace = {},
                onDismissSaveRefusal = {}
            )
        }
    }
}
