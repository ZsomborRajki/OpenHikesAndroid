package app.openhikes.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.KeptTileQuota
import com.android.tools.screenshot.PreviewTest

/*
 * Settings' Storage section when Stadia's allowance for kept tiles is full: the note under *Maps
 * Saved with Hikes* saying so and how to free room, read with the amount.
 */

@PreviewTest
@Preview(name = "Storage Stadia Allowance Full Light", showBackground = true, widthDp = 411)
@Composable
fun SettingsStorageAllowanceFullPreview() {
    AllowanceFullPreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(
    name = "Storage Stadia Allowance Full Dark Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 1400,
    fontScale = 2.0f
)
@Composable
fun SettingsStorageAllowanceFullDarkLargeFontPreview() {
    AllowanceFullPreviewSurface(darkTheme = true)
}

@Composable
private fun AllowanceFullPreviewSurface(darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Box(modifier = Modifier.padding(16.dp)) {
                SettingsStorageSection(
                    offlineMapsBytes = 2_410_000_000L,
                    photoBytes = 186_000_000L,
                    mapCacheBytes = 47_300_000L,
                    canClearMapCache = true,
                    keptTileBytes = 63_800_000L,
                    autoSavesTiles = true,
                    actions = SettingsStorageActions(),
                    fullKeptTileQuotas = setOf(KeptTileQuota.STADIA)
                )
            }
        }
    }
}
