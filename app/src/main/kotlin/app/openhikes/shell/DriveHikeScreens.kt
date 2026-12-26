package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import app.openhikes.core.data.DriveLibraryChanges
import app.openhikes.core.ui.navigation.HikeScopedRoute
import app.openhikes.core.ui.navigation.HoldsBackRoute

/** Leave open forms in peace. A deleted hike closes as it would after Delete in its sheet. */
@Composable
internal fun DriveHikeScreens(controllers: ShellNavControllers, changes: DriveLibraryChanges?) {
    if (changes == null) return
    DisposableEffect(changes) {
        onDispose { changes.editing = emptySet() }
    }
    LaunchedEffect(controllers, changes) {
        snapshotFlow {
            controllers.backStack.filterIsInstance<HoldsBackRoute>()
                .mapNotNull { (it as? HikeScopedRoute)?.hikeId }
                .toSet()
        }.collect { changes.editing = it }
    }
    LaunchedEffect(controllers, changes) {
        changes.deleted.collect { ids ->
            if (ids.isNotEmpty()) {
                ids.forEach { controllers.navigator.removeRoutesForHike(it) }
                changes.handled(ids)
            }
        }
    }
}
