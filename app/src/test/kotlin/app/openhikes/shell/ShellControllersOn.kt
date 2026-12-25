package app.openhikes.shell

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.ui.navigation.OpenHikesNavigator

/** The shell's controllers over the open screens [routes], for a test that needs no composition. */
internal fun shellControllersOn(
    vararg routes: NavKey,
    detent: SheetDetent = SheetDetent.HALF
): ShellNavControllers {
    val backStack = NavBackStack(*routes)
    return ShellNavControllers(
        sheetDetentState = mutableStateOf(detent),
        detentMemory = SheetDetentMemory(mutableStateOf(null), mutableStateOf(emptyList())),
        isSearchActiveState = mutableStateOf(false),
        isCommunitySelectedState = mutableStateOf(false),
        backStack = backStack,
        navigator = OpenHikesNavigator(backStack)
    )
}
