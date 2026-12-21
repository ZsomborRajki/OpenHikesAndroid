package app.openhikes.core.map

import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the OpenHikes map asked for a tile it could not have, or had to draw from a coarser one,
 * since it last loaded everything anew.
 *
 * MapLibre does not ask again for a custom source's tile that failed, so the map's sources are made
 * anew when the connection comes back. That clears the whole screen for a moment, so it is done
 * only when something noted here is there to be gained: ground that stayed drawn is left alone.
 */
@Singleton
class MissingMapTiles @Inject constructor() {
    private val anyMissing = AtomicBoolean(false)

    fun note() {
        anyMissing.set(true)
    }

    /** Whether any was noted since the last call. */
    fun take(): Boolean = anyMissing.getAndSet(false)
}
