package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalFocusManager
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute

/**
 * What the home chips need from outside the navigation host: whether community browsing is
 * offered at all, and the app-level effects of using a chip (first-run tips, clearing the
 * community overlay from the map).
 */
@Immutable
internal data class ShellHomeChipHooks(
    val showsCommunityChip: Boolean = false,
    val onCommunitySelected: () -> Unit = {},
    val onStopCommunityBrowsing: () -> Unit = {},
    val onTrailMakerOpened: () -> Unit = {},
    val onBrowseTrailsAround: (GeoCoordinate) -> Unit = {}
)

/**
 * Hooks for the production shell. UI test launches offer community browsing only when they
 * configure a community scenario, so unrelated journeys never reach for the network.
 */
internal fun shellHomeChipHooks(
    launchConfig: LaunchConfig,
    communityChrome: MapCommunityChromeState,
    tipChrome: MapTipChromeState
): ShellHomeChipHooks = ShellHomeChipHooks(
    showsCommunityChip = !launchConfig.isUiTesting || launchConfig.communityScenarioName != null,
    onCommunitySelected = communityChrome.onBrowsingSelected,
    onStopCommunityBrowsing = communityChrome.onStopBrowsing,
    onBrowseTrailsAround = communityChrome.onBrowseTrailsAround,
    onTrailMakerOpened = { tipChrome.onCreationPillUsed(FirstRunTip.MAKE_TRAIL) }
)

/**
 * The home chips' state and actions. The *Community trails* selection lives on [controllers], with
 * the rest of the shell's saved navigation state, so it survives pushed routes, rotation, and the
 * chips moving between the map and the side panel.
 */
@Composable
internal fun rememberHomeChips(
    controllers: ShellNavControllers,
    hooks: ShellHomeChipHooks,
    exitSearch: () -> Unit,
    onOpenTrailMaker: () -> Unit
): HomeChipsState {
    val focusManager = LocalFocusManager.current
    val currentHooks by rememberUpdatedState(hooks)
    val currentExitSearch by rememberUpdatedState(exitSearch)
    val currentOnOpenTrailMaker by rememberUpdatedState(onOpenTrailMaker)
    // The library owns the picker and its result, even when the chip is tapped over Community trails.
    var importRequested by remember { mutableStateOf(false) }
    return HomeChipsState(
        showsCommunityChip = hooks.showsCommunityChip,
        isCommunitySelected = controllers.isCommunitySelected,
        onToggleCommunity = { controllers.toggleCommunityBrowsing(currentHooks) },
        onOpenTrailMaker = {
            currentHooks.onTrailMakerOpened()
            currentOnOpenTrailMaker()
        },
        importRequested = importRequested,
        onImportRequestConsumed = { importRequested = false },
        onImportGpx = {
            if (controllers.isSearchActive) currentExitSearch()
            focusManager.clearFocus(force = true)
            if (controllers.isCommunitySelected) controllers.toggleCommunityBrowsing(currentHooks)
            if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
            importRequested = true
        },
        onOpenOfflineMaps = {
            controllers.openOfflineMaps(currentExitSearch) { focusManager.clearFocus(force = true) }
        }
    )
}

/**
 * Opens Offline Maps over the live map, the way the Map Modes shortcut does, so countries can be
 * picked by tapping them.
 */
internal fun ShellNavControllers.openOfflineMaps(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    if (isSearchActive) exitSearch()
    clearFocus()
    navigateWithMapShowing(OfflineMapsRoute(overMap = true))
}

/**
 * Opens Trail Maker, or returns to it, with the sheet at its half detent: route points are placed by
 * tapping the map.
 */
internal fun ShellNavControllers.openTrailMaker(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    clearFocus()
    returnToOrOpen(TrailMakerRoute, exitSearch)
    sheetDetent = SheetDetent.HALF
}

/**
 * Opens [route] with the sheet at its half detent, lowering a fully expanded sheet as well as
 * raising a peeking one, for a screen used by tapping the map (picking countries) that would
 * otherwise open with the map all but covered.
 */
private fun ShellNavControllers.navigateWithMapShowing(route: OpenHikesRoute) {
    sheetDetent = SheetDetent.HALF
    if (backStack.lastOrNull() != route) navigator.navigate(route)
}

/**
 * Switches the home sheet between the hiker's own library and community trails. Leaving community
 * browsing also takes its trails off the map.
 */
internal fun ShellNavControllers.toggleCommunityBrowsing(hooks: ShellHomeChipHooks) {
    if (isCommunitySelected) {
        hooks.onStopCommunityBrowsing()
    } else {
        hooks.onCommunitySelected()
    }
    isCommunitySelected = !isCommunitySelected
}
