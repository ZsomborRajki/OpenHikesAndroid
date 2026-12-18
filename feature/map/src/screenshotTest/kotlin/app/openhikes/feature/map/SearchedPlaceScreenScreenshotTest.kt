package app.openhikes.feature.map

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import com.android.tools.screenshot.PreviewTest

private val SampleLakeCoordinate = GeoCoordinate(latitude = 47.7195, longitude = 12.8320)
private val SamplePinCoordinate = GeoCoordinate(latitude = 47.721204, longitude = 12.833015)

/** A trailhead name long enough to wrap beside Close at 200%, as German place names often are. */
private const val LONG_PLACE_NAME = "Wanderparkplatz Thumsee am Fuß des Ristfeuchthorns bei Bad Reichenhall"
private const val LONG_PLACE_SUBTITLE = "Schneizlreuth, Berchtesgadener Land, Bavaria, Germany"

/** A place found in map search: its name and region, with the weather and community trails around it. */
@PreviewTest
@Preview(name = "Searched Place Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun SearchedPlaceLightPreview() {
    SearchedPlacePreview(
        darkTheme = false,
        title = "Thumsee",
        subtitle = "Schneizlreuth, Bavaria, Germany",
        coordinate = SampleLakeCoordinate,
        offersTrailsNearby = true
    )
}

@PreviewTest
@Preview(name = "Searched Place Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun SearchedPlaceDarkPreview() {
    SearchedPlacePreview(
        darkTheme = true,
        title = "Thumsee",
        subtitle = "Schneizlreuth, Bavaria, Germany",
        coordinate = SampleLakeCoordinate,
        offersTrailsNearby = true
    )
}

/**
 * A pin dropped with a long press: no region under its name, and only the weather where community
 * trails are not offered.
 */
@PreviewTest
@Preview(name = "Dropped Pin Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun DroppedPinDarkPreview() {
    SearchedPlacePreview(
        darkTheme = true,
        title = "Dropped pin",
        subtitle = "",
        coordinate = SamplePinCoordinate,
        offersTrailsNearby = false
    )
}

@PreviewTest
@Preview(name = "Dropped Pin Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun DroppedPinLightPreview() {
    SearchedPlacePreview(
        darkTheme = false,
        title = "Dropped pin",
        subtitle = "",
        coordinate = SamplePinCoordinate,
        offersTrailsNearby = false
    )
}

/**
 * A long name wraps beside Close at 200%, the region under it wraps whole, and the chips scroll
 * sideways rather than wrap.
 */
@PreviewTest
@Preview(
    name = "Searched Place Long Name Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun SearchedPlaceLongNameLargeFontPreview() {
    SearchedPlacePreview(
        darkTheme = false,
        title = LONG_PLACE_NAME,
        subtitle = LONG_PLACE_SUBTITLE,
        coordinate = SampleLakeCoordinate,
        offersTrailsNearby = true
    )
}

/**
 * The same name at 200% in the side panel of an 800 × 400 dp landscape phone: the header keeps the
 * name to its share of the short window, so it ends in an ellipsis that opens the whole of it, and
 * the region under it wraps whole.
 */
@PreviewTest
@Preview(
    name = "Searched Place Long Name Side Panel 200%",
    showBackground = true,
    widthDp = 336,
    heightDp = 376,
    fontScale = 2.0f
)
@Composable
fun SearchedPlaceLongNameSidePanelPreview() {
    SearchedPlacePreview(
        darkTheme = true,
        title = LONG_PLACE_NAME,
        subtitle = LONG_PLACE_SUBTITLE,
        coordinate = SampleLakeCoordinate,
        offersTrailsNearby = true
    )
}

@Composable
private fun SearchedPlacePreview(
    darkTheme: Boolean,
    title: String,
    subtitle: String,
    coordinate: GeoCoordinate,
    offersTrailsNearby: Boolean
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            SearchedPlaceScreen(
                title = title,
                subtitle = subtitle,
                coordinate = coordinate,
                actions = SearchedPlaceActions(onShowTrailsNearby = if (offersTrailsNearby) ({}) else null)
            )
        }
    }
}
