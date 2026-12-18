package app.openhikes.shell

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.WindowCompat
import app.openhikes.core.model.MapStyleId
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MapStatusBarAppearanceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun followsMapChromeWhenMapSitsBehindStatusBar() {
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.OPENHIKES_DARK,
                shellLayout = ShellLayout.BOTTOM_SHEET,
                sheetDetent = SheetDetent.HALF,
                fillsEntireWindow = false,
                isPhotoViewerCoveringMap = false,
                isSystemDark = false
            )
        ).isTrue()
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK,
                shellLayout = ShellLayout.SIDE_PANEL,
                sheetDetent = SheetDetent.PEEK,
                fillsEntireWindow = false,
                isPhotoViewerCoveringMap = false,
                isSystemDark = false
            )
        ).isTrue()
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.OPENHIKES_TERRAIN,
                shellLayout = ShellLayout.BOTTOM_SHEET,
                sheetDetent = SheetDetent.PEEK,
                fillsEntireWindow = false,
                isPhotoViewerCoveringMap = false,
                isSystemDark = true
            )
        ).isFalse()
        // Satellite imagery is dark whatever the phone's theme.
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.STADIA_SATELLITE,
                shellLayout = ShellLayout.BOTTOM_SHEET,
                sheetDetent = SheetDetent.PEEK,
                fillsEntireWindow = false,
                isPhotoViewerCoveringMap = false,
                isSystemDark = false
            )
        ).isTrue()
    }

    @Test
    fun followsCoveringSurfaceWhenSheetPhotoViewerOrFullWindowCoversTop() {
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK,
                shellLayout = ShellLayout.BOTTOM_SHEET,
                sheetDetent = SheetDetent.EXPANDED,
                fillsEntireWindow = false,
                isPhotoViewerCoveringMap = false,
                isSystemDark = false
            )
        ).isFalse()
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.OPENHIKES,
                shellLayout = ShellLayout.BOTTOM_SHEET,
                sheetDetent = SheetDetent.EXPANDED,
                fillsEntireWindow = false,
                isPhotoViewerCoveringMap = true,
                isSystemDark = false
            )
        ).isTrue()
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.OPENHIKES_DARK,
                shellLayout = ShellLayout.BOTTOM_SHEET,
                sheetDetent = SheetDetent.HALF,
                fillsEntireWindow = true,
                isPhotoViewerCoveringMap = false,
                isSystemDark = false
            )
        ).isFalse()
        assertThat(
            resolveStatusBarUsesLightIcons(
                mapStyleId = MapStyleId.OPENHIKES,
                shellLayout = ShellLayout.BOTTOM_SHEET,
                sheetDetent = SheetDetent.EXPANDED,
                fillsEntireWindow = false,
                isPhotoViewerCoveringMap = false,
                isSystemDark = false,
                isWeatherDetailOpen = true
            )
        ).isTrue()
    }

    @Test
    fun syncMapStatusBarAppearanceUpdatesWindowInsetsControllerAndRestoresOnDispose() {
        var styleId by mutableStateOf(MapStyleId.OPENHIKES)
        var sheetDetent by mutableStateOf(SheetDetent.HALF)
        var attached by mutableStateOf(true)

        composeRule.setContent {
            if (attached) {
                SyncMapStatusBarAppearance(
                    mapStyleId = styleId,
                    shellLayout = ShellLayout.BOTTOM_SHEET,
                    sheetDetent = sheetDetent,
                    fillsEntireWindow = false,
                    isPhotoViewerCoveringMap = false
                )
            }
        }
        composeRule.waitForIdle()

        val controller = WindowCompat.getInsetsController(
            composeRule.activity.window,
            composeRule.activity.window.decorView
        )
        // Light OpenHikes map -> light status bar appearance (dark icons).
        assertThat(controller.isAppearanceLightStatusBars).isTrue()

        // Switching to OpenHikes Terrain Dark flips to dark status bar appearance (light icons).
        composeRule.runOnIdle { styleId = MapStyleId.OPENHIKES_TERRAIN_DARK }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isFalse()

        // Expanding the light bottom sheet over the dark map restores dark icons.
        composeRule.runOnIdle { sheetDetent = SheetDetent.EXPANDED }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isTrue()

        // Collapsing back to HALF flips back to light icons; disposing restores system polarity.
        composeRule.runOnIdle { sheetDetent = SheetDetent.HALF }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isFalse()

        composeRule.runOnIdle { attached = false }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isTrue()
    }
}
