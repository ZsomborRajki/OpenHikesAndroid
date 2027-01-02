package app.openhikes.feature.places

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.PlacesNearbyEntry
import app.openhikes.core.model.TrailPlaceAroundEntry
import app.openhikes.core.model.TrailPlaceFact
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import com.android.tools.screenshot.PreviewTest

private val NearbyHikeId = HikeId("preview-nearby")

private fun nearbyRow(
    id: String,
    name: String,
    symbol: TrailPlaceSymbol,
    coordinate: GeoCoordinate,
    osm: TrailPlaceOsm? = null
) = TrailPlaceRow(
    place = TrailPoint(
        id = id,
        hikeId = NearbyHikeId,
        coordinate = coordinate,
        name = name,
        symbol = symbol.rawValue,
        osm = osm
    )
)

private val SummitRow = nearbyRow(
    id = "preview-summit",
    name = "Ristfeuchthorn",
    symbol = TrailPlaceSymbol.SUMMIT,
    coordinate = GeoCoordinate(47.7268, 12.8204),
    osm = TrailPlaceOsm(
        elementType = "node",
        elementId = 9_100_011L,
        facts = listOf(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "1569"))
    )
)

/** The hut is already on the hike; the summit and the spring are offered with an Add button. */
private val SampleEntries = listOf(
    PlacesNearbyEntry(
        entry = TrailPlaceAroundEntry(
            row = nearbyRow("preview-hut", "Seehaus Hut", TrailPlaceSymbol.SHELTER, GeoCoordinate(47.7201, 12.8312)),
            isAdded = true
        ),
        meters = 140.0
    ),
    PlacesNearbyEntry(
        entry = TrailPlaceAroundEntry(
            row = nearbyRow(
                "preview-spring",
                "Thumsee Spring",
                TrailPlaceSymbol.WATER,
                GeoCoordinate(47.7189, 12.8261)
            ),
            isAdded = false
        ),
        meters = 420.0
    ),
    PlacesNearbyEntry(entry = TrailPlaceAroundEntry(row = SummitRow, isAdded = false), meters = 1_850.0)
)

/**
 * Long German compound names, as trailheads and viewpoints in the Alps are named: at 200% the
 * distance moves under each name, so the name keeps the row's width and breaks between words.
 */
private val LongEntries = listOf(
    PlacesNearbyEntry(
        entry = TrailPlaceAroundEntry(
            row = nearbyRow(
                "preview-long-parking",
                "Wanderparkplatz Thumsee am Fuß des Ristfeuchthorns",
                TrailPlaceSymbol.PARKING,
                GeoCoordinate(47.7192, 12.8338)
            ),
            isAdded = false
        ),
        meters = 260.0
    ),
    PlacesNearbyEntry(
        entry = TrailPlaceAroundEntry(
            row = nearbyRow(
                "preview-long-view",
                "Aussichtspunkt über dem Thumsee und dem Saalachtal",
                TrailPlaceSymbol.VIEWPOINT,
                GeoCoordinate(47.7231, 12.8275)
            ),
            isAdded = true
        ),
        meters = 910.0
    )
)

@PreviewTest
@Preview(name = "Places Nearby Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbyLightPreview() {
    PlacesNearbyPreview(darkTheme = false, uiState = PlacesNearbyUiState(entries = SampleEntries))
}

/** The first search of the area on the map is still out. */
@PreviewTest
@Preview(name = "Places Nearby Searching Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbySearchingDarkPreview() {
    PlacesNearbyPreview(darkTheme = true, uiState = PlacesNearbyUiState(isSearching = true))
}

/** OpenStreetMap answered with nothing of the kinds shown, with Water and Shelters turned off. */
@PreviewTest
@Preview(name = "Places Nearby Empty Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbyEmptyLightPreview() {
    PlacesNearbyPreview(
        darkTheme = false,
        uiState = PlacesNearbyUiState(
            hasAnsweredEmpty = true,
            shownSymbols = PlacesNearbyUiState().shownSymbols - TrailPlaceSymbol.WATER - TrailPlaceSymbol.SHELTER
        )
    )
}

/** Every kind is off, so there is nothing to look for; the hut on the hike stays listed. */
@PreviewTest
@Preview(name = "Places Nearby Every Kind Off Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbyEveryKindOffDarkPreview() {
    PlacesNearbyPreview(
        darkTheme = true,
        uiState = PlacesNearbyUiState(
            needsKind = true,
            shownSymbols = emptySet(),
            entries = SampleEntries.filter { it.entry.isAdded }
        )
    )
}

/** The map shows too wide an area to search. */
@PreviewTest
@Preview(name = "Places Nearby Zoom In Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbyZoomInDarkPreview() {
    PlacesNearbyPreview(darkTheme = true, uiState = PlacesNearbyUiState(isZoomedOutTooFar = true))
}

/** The search failed and this device holds nothing for the area, so Try Again is offered. */
@PreviewTest
@Preview(name = "Places Nearby Search Failed Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbySearchFailedLightPreview() {
    PlacesNearbyPreview(darkTheme = false, uiState = PlacesNearbyUiState(outage = PlaceSearchOutage.RATE_LIMITED))
}

/** A place picked from the list or the map opens its card in place of the list. */
@PreviewTest
@Preview(name = "Places Nearby Selected Place Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbySelectedPlaceDarkPreview() {
    PlacesNearbyPreview(
        darkTheme = true,
        uiState = PlacesNearbyUiState(
            entries = SampleEntries,
            selectedCard = SelectedAroundCard(row = SummitRow, isOnHike = false)
        )
    )
}

/** Adding a place to the hike could not be saved; the dialog says so over the list. */
@PreviewTest
@Preview(name = "Places Nearby Save Refused Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PlacesNearbySaveRefusedDarkPreview() {
    PlacesNearbyPreview(
        darkTheme = true,
        uiState = PlacesNearbyUiState(entries = SampleEntries, showSaveRefusal = true)
    )
}

/**
 * The same long names at 200% in the side panel at its narrowest, a landscape phone's 336 dp,
 * given a tablet's height so the list shows under the chips. A word wider than the whole row
 * breaks where the line runs out, with no hyphen the place's language might not put there.
 */
@PreviewTest
@Preview(
    name = "Places Nearby Side Panel 200%",
    showBackground = true,
    widthDp = 336,
    heightDp = 776,
    fontScale = 2.0f
)
@Composable
fun PlacesNearbySidePanelLargeFontPreview() {
    PlacesNearbyPreview(darkTheme = true, uiState = PlacesNearbyUiState(entries = LongEntries))
}

/** Offline at 200%: places already on this device stay listed under the outage line. */
@PreviewTest
@Preview(
    name = "Places Nearby Offline Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun PlacesNearbyOfflineLargeFontPreview() {
    PlacesNearbyPreview(
        darkTheme = false,
        uiState = PlacesNearbyUiState(outage = PlaceSearchOutage.OFFLINE, entries = LongEntries)
    )
}

@Composable
private fun PlacesNearbyPreview(darkTheme: Boolean, uiState: PlacesNearbyUiState) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            PlacesNearbyScreen(
                uiState = uiState,
                onBack = {},
                onToggleSymbol = { _, _ -> },
                onRetry = {},
                onOpenPlace = {},
                onAddPlace = {},
                onCloseCard = {},
                onShareCard = {},
                onOpenUrl = {},
                onDismissSaveRefusal = {}
            )
        }
    }
}
