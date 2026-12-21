package app.openhikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.model.MapScaleBar
import app.openhikes.core.model.MapScaleUnit
import app.openhikes.shell.HomeChipRow
import app.openhikes.shell.HomeChipRowOverMapPadding
import app.openhikes.shell.HomeChipsState
import app.openhikes.shell.MapScaleBarIndicator
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Home Chips Over Map Light", showBackground = true, widthDp = 411, heightDp = 72)
@Composable
fun HomeChipsOverMapLightPreview() {
    HomeChipsPreviewHost(darkTheme = false, floatsOverMap = true, isCommunitySelected = false)
}

@PreviewTest
@Preview(name = "Home Chips Over Map Community Selected Dark", showBackground = true, widthDp = 411, heightDp = 72)
@Composable
fun HomeChipsOverMapCommunitySelectedDarkPreview() {
    HomeChipsPreviewHost(darkTheme = true, floatsOverMap = true, isCommunitySelected = true)
}

@PreviewTest
@Preview(name = "Home Chips In Side Panel Light", showBackground = true, widthDp = 320, heightDp = 72)
@Composable
fun HomeChipsInSidePanelLightPreview() {
    HomeChipsPreviewHost(darkTheme = false, floatsOverMap = false, isCommunitySelected = true)
}

@PreviewTest
@Preview(name = "Home Chips Font Scale 200", showBackground = true, widthDp = 411, heightDp = 96)
@Composable
fun HomeChipsFontScale200Preview() {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        HomeChipsPreviewHost(darkTheme = false, floatsOverMap = true, isCommunitySelected = false)
    }
}

@PreviewTest
@Preview(name = "Map Scale Bar Light", showBackground = true, widthDp = 160, heightDp = 64)
@Composable
fun MapScaleBarLightPreview() {
    MapScaleBarPreviewHost(
        darkTheme = false,
        bar = MapScaleBar(value = 200, unit = MapScaleUnit.METERS, widthDp = 80.0)
    )
}

@PreviewTest
@Preview(name = "Map Scale Bar Miles Dark", showBackground = true, widthDp = 160, heightDp = 64)
@Composable
fun MapScaleBarMilesDarkPreview() {
    MapScaleBarPreviewHost(darkTheme = true, bar = MapScaleBar(value = 2, unit = MapScaleUnit.MILES, widthDp = 92.0))
}

@Composable
private fun HomeChipsPreviewHost(darkTheme: Boolean, floatsOverMap: Boolean, isCommunitySelected: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        // Over the map the row sits on map tiles; in the panel, on the panel's own surface.
        val backdrop = if (floatsOverMap) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.mapSheetSurface
        }
        Box(modifier = Modifier.background(backdrop)) {
            HomeChipRow(
                chips = HomeChipsState(showsCommunityChip = true, isCommunitySelected = isCommunitySelected),
                floatsOverMap = floatsOverMap,
                contentPadding = HomeChipRowOverMapPadding
            )
        }
    }
}

@Composable
private fun MapScaleBarPreviewHost(darkTheme: Boolean, bar: MapScaleBar) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Box(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(16.dp)
        ) {
            MapScaleBarIndicator(bar = bar)
        }
    }
}
