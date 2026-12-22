package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.window.core.layout.WindowSizeClass

/**
 * Adaptive chrome posture for OpenHikes's map-first primary shell.
 */
enum class ShellLayout {
    BOTTOM_SHEET,
    SIDE_PANEL
}

/**
 * Resting snap positions for [MapBottomSheet].
 */
enum class SheetDetent {
    PEEK,
    HALF,
    EXPANDED
}

/**
 * Selects persistent bottom sheet vs. docked side panel strictly from the current app window's
 * [WindowSizeClass] so split-screen, foldables, and landscape phones adapt cleanly.
 */
fun resolveShellLayout(windowSizeClass: WindowSizeClass): ShellLayout {
    val isMediumOrWiderWidth =
        windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
    val isCompactHeight =
        !windowSizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
    return if (isMediumOrWiderWidth || isCompactHeight) {
        ShellLayout.SIDE_PANEL
    } else {
        ShellLayout.BOTTOM_SHEET
    }
}

/** Whether the compact sheet is fully expanded over the map. */
@Composable
internal fun rememberSheetCoversMap(controllers: ShellNavControllers, shellLayout: ShellLayout): State<Boolean> =
    remember(controllers, shellLayout) {
        derivedStateOf { shellLayout == ShellLayout.BOTTOM_SHEET && controllers.sheetDetent == SheetDetent.EXPANDED }
    }
