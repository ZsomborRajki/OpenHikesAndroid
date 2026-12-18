package app.openhikes.feature.hikes

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import com.android.tools.screenshot.PreviewTest

/*
 * The hike's Route Style row with no border picked: its swatch stands on the map's land and wears
 * the outline that map draws, black over a light map and white over a dark one, whichever theme the
 * phone uses.
 */

@PreviewTest
@Preview(name = "Route Style Row Light Map Dark Phone", showBackground = true, widthDp = 411, heightDp = 140)
@Composable
fun HikeOnMapCardLightMapPreview() {
    HikeOnMapCardPreviewSurface(darkTheme = true, mapChrome = MapChrome.LIGHT)
}

@PreviewTest
@Preview(name = "Route Style Row Dark Map Light Phone", showBackground = true, widthDp = 411, heightDp = 140)
@Composable
fun HikeOnMapCardDarkMapPreview() {
    HikeOnMapCardPreviewSurface(darkTheme = false, mapChrome = MapChrome.DARK)
}

@Composable
private fun HikeOnMapCardPreviewSurface(darkTheme: Boolean, mapChrome: MapChrome) {
    val hike = Hike(
        id = HikeId("preview-thumsee"),
        title = "Thumsee Loop",
        distanceMeters = 1_600.0,
        dateEpochMillis = 1_767_268_800_000L,
        tintHex = "#D85A17",
        routeBorderHex = RouteBorder.NONE_HEX,
        linePattern = RouteLinePattern.SOLID,
        route = listOf(RouteCoordinate(47.70, 12.83), RouteCoordinate(47.71, 12.84))
    )
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            HikeOnMapCard(hike = hike, mapChrome = mapChrome, onOpenRouteStyle = {})
        }
    }
}
