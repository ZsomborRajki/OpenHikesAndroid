package app.openhikes.shell

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import app.openhikes.core.model.MapStyleCatalog

/**
 * Determines whether the transparent status bar needs light icons (`isAppearanceLightStatusBars = false`)
 * based on whichever surface currently sits behind it:
 * - Full-screen dark photo viewer -> always light icons.
 * - Full-window routes, an expanded portrait bottom sheet, or Settings at full height in the side
 *   panel (all rendered in system theme) -> match [isSystemDark]. Beside that panel [SettingsMapScrim]
 *   keeps the icons legible over the map.
 * - Otherwise the live map draws behind the status bar -> follow the active map style's
 *   [app.openhikes.core.model.MapChrome].
 */
internal fun resolveStatusBarUsesLightIcons(
    mapStyleId: String,
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    fillsEntireWindow: Boolean,
    isPhotoViewerCoveringMap: Boolean,
    isSystemDark: Boolean
): Boolean = when {
    isPhotoViewerCoveringMap -> true
    fillsEntireWindow -> isSystemDark
    shellLayout == ShellLayout.BOTTOM_SHEET && sheetDetent == SheetDetent.EXPANDED -> isSystemDark
    else -> MapStyleCatalog.style(mapStyleId).chrome.resolveDarkTheme(isSystemDark)
}

/**
 * Keeps status bar icon polarity legible against the live map or covering chrome while the map
 * draws edge-to-edge behind the transparent status bar, restoring system polarity on dispose.
 */
@Composable
internal fun SyncMapStatusBarAppearance(
    mapStyleId: String,
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState
) {
    SyncMapStatusBarAppearance(
        mapStyleId = mapStyleId,
        shellLayout = shellLayout,
        sheetDetent = navHostState.sheetDetent,
        fillsEntireWindow = navHostState.fillsEntireWindow || navHostState.isSettingsOnTop,
        isPhotoViewerCoveringMap = navHostState.isPhotoViewerCoveringMap
    )
}

@Composable
internal fun SyncMapStatusBarAppearance(
    mapStyleId: String,
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    fillsEntireWindow: Boolean,
    isPhotoViewerCoveringMap: Boolean
) {
    val isSystemDark = isSystemInDarkTheme()
    val currentSystemDark by rememberUpdatedState(isSystemDark)
    val useLightIcons = resolveStatusBarUsesLightIcons(
        mapStyleId = mapStyleId,
        shellLayout = shellLayout,
        sheetDetent = sheetDetent,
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
