package app.openhikes.core.map

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Runs [move], a camera command, and returns once it is over, which it also is when something else
 * takes the camera: MapLibre cancels a move, though not its caller, as soon as a hand is on the map.
 *
 * Without this the command would count as under way for as long as the map is shown, and whoever
 * waits for it to end would never hear of it. A caller that is cancelled itself still ends here.
 */
internal suspend fun moveUnlessTakenOver(move: suspend () -> Unit) {
    try {
        move()
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
    }
}
