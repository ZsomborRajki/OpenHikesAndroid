package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileRoom
import app.openhikes.core.model.KeptTileShortfall
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapChrome
import com.android.tools.screenshot.PreviewTest

/*
 * The hike's On the Map card with the map tiles Auto-Save Tiles kept around it: what they take,
 * the delete button, and the note while more are being kept or the hike holds all one hike may,
 * or when Stadia's allowance had no room for part of the map around it.
 */

@PreviewTest
@Preview(name = "On the Map Keeping Tiles Light", showBackground = true, widthDp = 411)
@Composable
fun HikeKeptTilesKeepingPreview() {
    HikeKeptTilesPreviewSurface(
        darkTheme = false,
        keptTiles = HikeKeptTilesState(tileCount = 412, bytes = 18_400_000L, isSaving = true)
    )
}

@PreviewTest
@Preview(name = "On the Map Tiles At Limit Dark", showBackground = true, widthDp = 411)
@Composable
fun HikeKeptTilesAtLimitDarkPreview() {
    HikeKeptTilesPreviewSurface(
        darkTheme = true,
        keptTiles = HikeKeptTilesState(tileCount = 3_000, bytes = 132_000_000L, isSaving = true, isAtCap = true)
    )
}

@PreviewTest
@Preview(name = "On the Map Kept Tiles Large Font 200%", showBackground = true, widthDp = 411, fontScale = 2.0f)
@Composable
fun HikeKeptTilesLargeFontPreview() {
    HikeKeptTilesPreviewSurface(
        darkTheme = false,
        keptTiles = HikeKeptTilesState(tileCount = 86, bytes = 3_200_000L)
    )
}

@PreviewTest
@Preview(name = "On the Map Stadia Allowance Full Light", showBackground = true, widthDp = 411)
@Composable
fun HikeKeptTilesAllowanceFullPreview() {
    HikeKeptTilesPreviewSurface(
        darkTheme = false,
        keptTiles = HikeKeptTilesState(
            tileCount = 412,
            bytes = 18_400_000L,
            isSaving = true,
            shortfall = KeptTileShortfall(KeptTileQuota.STADIA, tileCount = 37, room = KeptTileRoom.NONE),
            savingQuota = KeptTileQuota.STADIA
        )
    )
}

@PreviewTest
@Preview(name = "On the Map Stadia Room Again Dark", showBackground = true, widthDp = 411)
@Composable
fun HikeKeptTilesRoomAgainDarkPreview() {
    HikeKeptTilesPreviewSurface(
        darkTheme = true,
        keptTiles = HikeKeptTilesState(
            tileCount = 12,
            bytes = 640_000L,
            shortfall = KeptTileShortfall(
                quota = KeptTileQuota.STADIA,
                tileCount = 37,
                room = KeptTileRoom.ALL,
                roomSources = setOf(KeptTileSource.STADIA_OUTDOORS, KeptTileSource.STAMEN_TERRAIN)
            )
        )
    )
}

@PreviewTest
@Preview(
    name = "On the Map Stadia Allowance Full Large Font 200%",
    showBackground = true,
    widthDp = 411,
    fontScale = 2.0f
)
@Composable
fun HikeKeptTilesAllowanceFullLargeFontPreview() {
    HikeKeptTilesPreviewSurface(
        darkTheme = false,
        keptTiles = HikeKeptTilesState(
            shortfall = KeptTileShortfall(KeptTileQuota.STADIA, tileCount = 37, room = KeptTileRoom.NONE)
        )
    )
}

@Composable
private fun HikeKeptTilesPreviewSurface(darkTheme: Boolean, keptTiles: HikeKeptTilesState) {
    val hike = Hike(
        id = HikeId("preview-kept-tiles"),
        title = "Thumsee Loop",
        distanceMeters = 6_400.0,
        dateEpochMillis = 1_767_268_800_000L
    )
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Box(modifier = Modifier.padding(16.dp)) {
                HikeOnMapCard(
                    hike = hike,
                    mapChrome = if (darkTheme) MapChrome.DARK else MapChrome.LIGHT,
                    onOpenRouteStyle = {},
                    keptTiles = keptTiles,
                    onDeleteKeptTiles = {}
                )
            }
        }
    }
}
