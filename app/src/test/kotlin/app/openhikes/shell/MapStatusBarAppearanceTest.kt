package app.openhikes.shell

import android.graphics.Insets
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.WalkShareRoute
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
    fun followsTheMapUnderALoweredSheetAndBesideTheSidePanel() {
        assertThat(usesLightIcons(DARK_MAP, isSystemDark = false, sheetDetent = SheetDetent.PEEK)).isTrue()
        assertThat(usesLightIcons(DARK_MAP, isSystemDark = false, sheetDetent = SheetDetent.HALF)).isTrue()
        assertThat(usesLightIcons(LIGHT_MAP, isSystemDark = true, sheetDetent = SheetDetent.PEEK)).isFalse()
        assertThat(usesLightIcons(LIGHT_MAP, isSystemDark = true, sheetDetent = SheetDetent.HALF)).isFalse()

        // The panel keeps the detent the sheet had before the window widened.
        assertThat(usesLightIcons(DARK_MAP, isSystemDark = false, shellLayout = ShellLayout.SIDE_PANEL)).isTrue()
        assertThat(usesLightIcons(LIGHT_MAP, isSystemDark = true, shellLayout = ShellLayout.SIDE_PANEL)).isFalse()
    }

    @Test
    fun followsTheMapAboveARaisedSheetThatStopsBelowWhatFloatsOverTheMap() {
        assertThat(usesLightIcons(DARK_MAP, isSystemDark = false, sheetExpandedTop = BELOW_SEARCH)).isTrue()
        assertThat(usesLightIcons(LIGHT_MAP, isSystemDark = true, sheetExpandedTop = BELOW_SEARCH)).isFalse()
    }

    @Test
    fun followsTheSystemThemeOnceTheRaisedSheetIsBehindTheIcons() {
        assertThat(usesLightIcons(DARK_MAP, isSystemDark = false, sheetExpandedTop = SheetTopSafeMargin)).isFalse()
        assertThat(usesLightIcons(LIGHT_MAP, isSystemDark = true, sheetExpandedTop = SheetTopSafeMargin)).isTrue()
    }

    @Test
    fun aSheetBehindOnlyTheLowerPartOfAShortStatusBarLeavesTheIconsOnTheMap() {
        assertThat(
            usesLightIcons(
                DARK_MAP,
                isSystemDark = false,
                sheetExpandedTop = SheetTopSafeMargin,
                statusBarHeight = SHORT_STATUS_BAR
            )
        ).isTrue()
    }

    @Test
    fun followsWhatFillsTheWindowWhateverTheMap() {
        assertThat(usesLightIcons(DARK_MAP, isSystemDark = false, fillsEntireWindow = true)).isFalse()
        assertThat(usesLightIcons(LIGHT_MAP, isSystemDark = true, fillsEntireWindow = true)).isTrue()
        assertThat(
            usesLightIcons(
                LIGHT_MAP,
                isSystemDark = false,
                fillsEntireWindow = true,
                hasBlackBackdrop = true
            )
        ).isTrue()
    }

    @Test
    fun walkShareEditorUsesLightIconsUntilReturningToTheHike() {
        val hikeId = HikeId("trail")
        val editor = WalkShareRoute(hikeId, "walk")
        val detail = HikeDetailRoute(hikeId)
        for (layout in ShellLayout.entries) {
            for (dark in listOf(false, true)) {
                assertThat(
                    usesLightIcons(
                        LIGHT_MAP,
                        isSystemDark = dark,
                        shellLayout = layout,
                        fillsEntireWindow = editor.fillsWindow(layout),
                        hasBlackBackdrop = editor.hasBlackBackdrop
                    )
                ).isTrue()
                assertThat(
                    usesLightIcons(
                        LIGHT_MAP,
                        isSystemDark = dark,
                        shellLayout = layout,
                        sheetDetent = SheetDetent.HALF,
                        fillsEntireWindow = detail.fillsWindow(layout),
                        hasBlackBackdrop = detail.hasBlackBackdrop
                    )
                ).isFalse()
            }
        }
    }

    @Test
    fun setsTheWindowsIconsAsTheSheetAndItsTopChangeAndRestoresThemOnDispose() {
        var styleId by mutableStateOf(LIGHT_MAP)
        var sheetDetent by mutableStateOf(SheetDetent.HALF)
        var sheetExpandedTop by mutableStateOf(BELOW_SEARCH)
        var attached by mutableStateOf(true)

        composeRule.setContent {
            if (attached) {
                SyncMapStatusBarAppearance(
                    mapStyleId = styleId,
                    shellLayout = ShellLayout.BOTTOM_SHEET,
                    sheetDetent = sheetDetent,
                    sheetExpandedTop = sheetExpandedTop,
                    fillsEntireWindow = false,
                    hasBlackBackdrop = false
                )
            }
        }
        composeRule.runOnIdle { showStatusBar() }
        composeRule.waitForIdle()

        val controller = WindowCompat.getInsetsController(
            composeRule.activity.window,
            composeRule.activity.window.decorView
        )
        // Light map -> light status bar appearance (dark icons).
        assertThat(controller.isAppearanceLightStatusBars).isTrue()

        // A dark map flips to dark status bar appearance (light icons).
        composeRule.runOnIdle { styleId = DARK_MAP }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isFalse()

        // Raised below the search, the light sheet leaves the dark map behind the icons.
        composeRule.runOnIdle { sheetDetent = SheetDetent.EXPANDED }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isFalse()

        // A screen with nothing over the map lets the raised sheet up behind them.
        composeRule.runOnIdle { sheetExpandedTop = SheetTopSafeMargin }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isTrue()

        // Lowering the sheet gives them back to the dark map; disposing restores system polarity.
        composeRule.runOnIdle { sheetDetent = SheetDetent.HALF }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isFalse()

        composeRule.runOnIdle { attached = false }
        composeRule.waitForIdle()
        assertThat(controller.isAppearanceLightStatusBars).isTrue()
    }

    private fun usesLightIcons(
        mapStyleId: String,
        isSystemDark: Boolean,
        shellLayout: ShellLayout = ShellLayout.BOTTOM_SHEET,
        sheetDetent: SheetDetent = SheetDetent.EXPANDED,
        sheetExpandedTop: Dp = SheetTopSafeMargin,
        statusBarHeight: Dp = STATUS_BAR,
        fillsEntireWindow: Boolean = false,
        hasBlackBackdrop: Boolean = false
    ): Boolean = resolveStatusBarUsesLightIcons(
        mapStyleId = mapStyleId,
        isSheetBehindStatusBar = isSheetBehindStatusBar(shellLayout, sheetDetent, sheetExpandedTop, statusBarHeight),
        fillsEntireWindow = fillsEntireWindow,
        hasBlackBackdrop = hasBlackBackdrop,
        isSystemDark = isSystemDark
    )

    private fun showStatusBar() {
        val statusBars = WindowInsets.Type.statusBars()
        val height = with(composeRule.density) { STATUS_BAR.roundToPx() }
        composeRule.activity.window.decorView.dispatchApplyWindowInsets(
            WindowInsets.Builder()
                .setInsetsIgnoringVisibility(statusBars, Insets.of(0, height, 0, 0))
                .build()
        )
    }

    private companion object {
        /** Drawn light, and dark, in either system theme. */
        const val LIGHT_MAP = MapStyleId.OPENHIKES_TERRAIN
        const val DARK_MAP = MapStyleId.OPENHIKES_TERRAIN_DARK

        /** Around the front camera of most phones, and on one without a cutout. */
        val STATUS_BAR = 50.dp
        val SHORT_STATUS_BAR = 24.dp
        val BELOW_SEARCH = 170.dp
    }
}
