package app.openhikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.shell.CommunitySearchPillOverlay
import app.openhikes.shell.MapCommunityChromeState
import app.openhikes.shell.SearchAreaPillOverlay
import com.android.tools.screenshot.PreviewTest

private val PillTopStartPadding = 16.dp
private val PillTopPadding = 16.dp

/** Community trails are on and the map has moved: the pill offers to search the new area. */
@PreviewTest
@Preview(name = "Search This Area Pill Light", showBackground = true, widthDp = 411, heightDp = 120)
@Composable
fun SearchThisAreaPillLightPreview() {
    CommunityPillPreview(darkTheme = false, pill = MapCommunitySearchPillState(isVisible = true))
}

/** A search is out: the pill says so and cannot be tapped again until it answers. */
@PreviewTest
@Preview(name = "Search This Area Pill Searching Dark", showBackground = true, widthDp = 411, heightDp = 120)
@Composable
fun SearchThisAreaPillSearchingDarkPreview() {
    CommunityPillPreview(
        darkTheme = true,
        pill = MapCommunitySearchPillState(isVisible = true, isSearching = true, isEnabled = false)
    )
}

/** The map shows too wide an area to search, so the pill is off until the hiker zooms in. */
@PreviewTest
@Preview(name = "Search This Area Pill Zoomed Out Light", showBackground = true, widthDp = 411, heightDp = 120)
@Composable
fun SearchThisAreaPillZoomedOutLightPreview() {
    CommunityPillPreview(darkTheme = false, pill = MapCommunitySearchPillState(isVisible = true, isEnabled = false))
}

/** The search found no trails: a plain notice under the pill. */
@PreviewTest
@Preview(name = "Search This Area Pill No Trails Dark", showBackground = true, widthDp = 411, heightDp = 200)
@Composable
fun SearchThisAreaPillNoTrailsDarkPreview() {
    CommunityPillPreview(
        darkTheme = true,
        pill = MapCommunitySearchPillState(isVisible = true, notice = CuratedTrailNotice.NoTrails)
    )
}

/** The search could not reach OpenStreetMap: the notice under the pill is a warning. */
@PreviewTest
@Preview(name = "Search This Area Pill Offline Light", showBackground = true, widthDp = 411, heightDp = 200)
@Composable
fun SearchThisAreaPillOfflineLightPreview() {
    CommunityPillPreview(
        darkTheme = false,
        pill = MapCommunitySearchPillState(isVisible = true, notice = CuratedTrailNotice.Offline)
    )
}

/** At 200% the label and the longest notice, which wraps whole onto as many lines as it needs. */
@PreviewTest
@Preview(
    name = "Search This Area Pill Rate Limited Font Scale 200",
    showBackground = true,
    widthDp = 411,
    heightDp = 280,
    fontScale = 2.0f
)
@Composable
fun SearchThisAreaPillRateLimitedFontScale200Preview() {
    CommunityPillPreview(
        darkTheme = false,
        pill = MapCommunitySearchPillState(isVisible = true, notice = CuratedTrailNotice.RateLimited)
    )
}

/** The same pill over the map while Places Nearby or Places Around Trail owns it. */
@PreviewTest
@Preview(name = "Places Search This Area Pill Light", showBackground = true, widthDp = 411, heightDp = 120)
@Composable
fun PlacesSearchThisAreaPillLightPreview() {
    PlacesPillPreview(darkTheme = false, pill = MapSearchAreaPillState(isVisible = true))
}

@PreviewTest
@Preview(
    name = "Places Search This Area Pill Searching Font Scale 200 Dark",
    showBackground = true,
    widthDp = 411,
    heightDp = 160,
    fontScale = 2.0f
)
@Composable
fun PlacesSearchThisAreaPillSearchingFontScale200DarkPreview() {
    PlacesPillPreview(
        darkTheme = true,
        pill = MapSearchAreaPillState(isVisible = true, isSearching = true, isEnabled = false)
    )
}

@Composable
private fun CommunityPillPreview(darkTheme: Boolean, pill: MapCommunitySearchPillState) {
    MapBackdrop(darkTheme = darkTheme) {
        CommunitySearchPillOverlay(
            chrome = MapCommunityChromeState(searchPill = { pill }),
            topStartPadding = PillTopStartPadding,
            topPadding = PillTopPadding
        )
    }
}

@Composable
private fun PlacesPillPreview(darkTheme: Boolean, pill: MapSearchAreaPillState) {
    MapBackdrop(darkTheme = darkTheme) {
        SearchAreaPillOverlay(pill = pill, topStartPadding = PillTopStartPadding, topPadding = PillTopPadding)
    }
}

/** A plain stand-in for the map tiles the pill floats over, as the other map chrome previews use. */
@Composable
private fun MapBackdrop(darkTheme: Boolean, content: @Composable () -> Unit) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            content()
        }
    }
}
