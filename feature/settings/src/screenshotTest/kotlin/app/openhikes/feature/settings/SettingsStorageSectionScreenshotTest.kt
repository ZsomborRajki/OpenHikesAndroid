package app.openhikes.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Storage Light", showBackground = true, widthDp = 411)
@Composable
fun SettingsStorageMeasuredPreview() {
    StorageSectionPreviewSurface(
        darkTheme = false,
        offlineMapsBytes = 2_410_000_000L,
        photoBytes = 186_000_000L,
        mapCacheBytes = 47_300_000L
    )
}

@PreviewTest
@Preview(name = "Storage Dark", showBackground = true, widthDp = 411)
@Composable
fun SettingsStorageMeasuredDarkPreview() {
    StorageSectionPreviewSurface(
        darkTheme = true,
        offlineMapsBytes = 2_410_000_000L,
        photoBytes = 186_000_000L,
        mapCacheBytes = 47_300_000L
    )
}

@PreviewTest
@Preview(
    name = "Storage Clearing Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 1300,
    fontScale = 2.0f
)
@Composable
fun SettingsStorageClearingLargeFontPreview() {
    StorageSectionPreviewSurface(
        darkTheme = false,
        offlineMapsBytes = 0L,
        photoBytes = 186_000_000L,
        mapCacheBytes = null,
        autoSavesTiles = false
    )
}

@Composable
private fun StorageSectionPreviewSurface(
    darkTheme: Boolean,
    offlineMapsBytes: Long,
    photoBytes: Long?,
    mapCacheBytes: Long?,
    keptTileBytes: Long? = 63_800_000L,
    autoSavesTiles: Boolean = true
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Box(modifier = Modifier.padding(16.dp)) {
                SettingsStorageSection(
                    offlineMapsBytes = offlineMapsBytes,
                    photoBytes = photoBytes,
                    mapCacheBytes = mapCacheBytes,
                    canClearMapCache = (mapCacheBytes ?: 0L) > 0L,
                    keptTileBytes = keptTileBytes,
                    autoSavesTiles = autoSavesTiles,
                    actions = SettingsStorageActions()
                )
            }
        }
    }
}
