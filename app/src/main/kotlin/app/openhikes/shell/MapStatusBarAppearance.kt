package app.openhikes.shell

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.core.view.WindowCompat
import app.openhikes.core.model.MapStyleCatalog

/**
 * Determines whether the transparent status bar needs light icons (`isAppearanceLightStatusBars = false`)
 * based on what lies behind its clock and battery:
 * - Full-screen dark photo viewer -> always light icons.
 * - Full-window routes, Settings at full height in the side panel, or a bottom sheet raised behind
 *   the icons ([isSheetBehindStatusBar]) -> match [isSystemDark], the theme sheet and panel are drawn
 *   in. Beside that panel [SettingsMapScrim] keeps the icons legible over the map.
 * - Otherwise the live map -> follow the active map style's [app.openhikes.core.model.MapChrome], which
 *   need not match the system theme. A fully raised sheet leaves the map there too wherever it stops
 *   below something that floats over the map: the home search and chips, or a hike's buttons.
 */
internal fun resolveStatusBarUsesLightIcons(
    mapStyleId: String,
    isSheetBehindStatusBar: Boolean,
    fillsEntireWindow: Boolean,
    isPhotoViewerCoveringMap: Boolean,
    isSystemDark: Boolean
): Boolean = when {
    isPhotoViewerCoveringMap -> true
    fillsEntireWindow || isSheetBehindStatusBar -> isSystemDark
    else -> MapStyleCatalog.style(mapStyleId).chrome.resolveDarkTheme(isSystemDark)
}

/**
 * Whether the bottom sheet resting at [sheetDetent] lies behind the clock and battery. Only the fully
 * raised one can, and [sheetExpandedTop] is the very edge [MapBottomSheet] stops it at. The icons are
 * drawn around the middle of the status bar, so a sheet that covers less than its lower half leaves
 * them on the map.
 *
 * It asks for the detent, which changes once when the sheet is sent to another or settles on it, never
 * for where the sheet is on the way. So neither a drag nor the spring after it flickers the icons or
 * recomposes anything here.
 */
internal fun isSheetBehindStatusBar(
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    sheetExpandedTop: Dp,
    statusBarHeight: Dp
): Boolean = shellLayout == ShellLayout.BOTTOM_SHEET &&
    sheetDetent == SheetDetent.EXPANDED &&
    sheetExpandedTop <= statusBarHeight / 2

/**
 * Keeps status bar icon polarity legible against the live map or covering chrome while the map
 * draws edge-to-edge behind the transparent status bar, restoring system polarity on dispose.
 *
 * [sheetExpandedTop] must be the value [MapBottomSheet] is given, so that the two cannot disagree.
 */
@Composable
internal fun SyncMapStatusBarAppearance(
    mapStyleId: String,
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    sheetExpandedTop: Dp
) {
    SyncMapStatusBarAppearance(
        mapStyleId = mapStyleId,
        shellLayout = shellLayout,
        sheetDetent = navHostState.sheetDetent,
        sheetExpandedTop = sheetExpandedTop,
        fillsEntireWindow = navHostState.fillsEntireWindow || navHostState.isSettingsOnTop,
        isPhotoViewerCoveringMap = navHostState.isPhotoViewerCoveringMap
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SyncMapStatusBarAppearance(
    mapStyleId: String,
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    sheetExpandedTop: Dp,
    fillsEntireWindow: Boolean,
    isPhotoViewerCoveringMap: Boolean
) {
    val isSystemDark = isSystemInDarkTheme()
    val currentSystemDark by rememberUpdatedState(isSystemDark)
    // The height it has when shown: it is still sliding back in as the photo viewer closes.
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    val useLightIcons = resolveStatusBarUsesLightIcons(
        mapStyleId = mapStyleId,
        isSheetBehindStatusBar = isSheetBehindStatusBar(shellLayout, sheetDetent, sheetExpandedTop, statusBarHeight),
        fillsEntireWindow = fillsEntireWindow,
        isPhotoViewerCoveringMap = isPhotoViewerCoveringMap,
        isSystemDark = isSystemDark
    )
    val view = LocalView.current
    val window = view.context.findActivity()?.window

    if (!view.isInEditMode && window != null) {
        DisposableEffect(window, view, useLightIcons) {
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !useLightIcons
            onDispose {}
        }
        DisposableEffect(window, view) {
            onDispose {
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !currentSystemDark
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
