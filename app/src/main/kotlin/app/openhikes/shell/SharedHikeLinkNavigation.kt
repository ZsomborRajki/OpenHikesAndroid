package app.openhikes.shell

import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.ui.navigation.SharedHikeRoute

/**
 * Shows a hike opened from its `openhikes.app` link over whatever is open, a recording or a walk
 * included, so Back returns to it. A second link replaces a shared hike already on top rather than
 * piling up, the same link again leaves it as it is, and a link already open deeper down is brought
 * to the top instead of being opened twice.
 */
internal fun openSharedHikeFromLink(
    controllers: ShellNavControllers,
    linkId: SharedHikeLinkId,
    onExitSearch: () -> Unit
) {
    if (controllers.isSearchActive) onExitSearch()
    if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
    val target = SharedHikeRoute(linkId.value)
    if (controllers.backStack.lastOrNull() == target) return
    // The same link deeper in the stack moves up rather than appearing twice.
    controllers.navigator.removeRoutesMatching { it == target }
    if (controllers.backStack.lastOrNull() is SharedHikeRoute) {
        controllers.navigator.replaceTop(target)
    } else {
        controllers.navigator.navigate(target)
    }
}
