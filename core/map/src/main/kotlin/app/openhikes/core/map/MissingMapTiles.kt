package app.openhikes.core.map

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether one set of the live map's sources has to be made anew because the connection came back.
 *
 * MapLibre does not ask again for a custom source's tile it was answered, or that failed, so a set
 * that asked for a tile while there was no connection goes on showing what it got: nothing, a
 * coarser tile's cut, or an older copy. Making the sources anew asks again, but clears the whole
 * screen for a moment, so it is done by one rule: **a tile was asked for before the connection came
 * back, and answered with anything but what the archive in use or a downloaded country holds.**
 *
 * It does not matter whether the answer came before or after the connection did. A tile asked for
 * since then never counts, so a server that fails with a connection up does not have the sources
 * made anew in a loop, only the tiles that failed asked for again ([LiveMapTileRetries]): a set of
 * sources is replaced at most once for each time the connection comes back.
 *
 * Each set has its own instance, and what a set no longer drawn still answers is noted in its own.
 */
internal class MissingMapTiles {
    private val lock = Any()
    private var returns = 0
    private var earliestMissing: Int? = null
    private val due = MutableStateFlow(false)

    /** Whether the sources are to be made anew. Stays `true`: the new ones have an instance of their own. */
    val areDue: StateFlow<Boolean> = due.asStateFlow()

    /** When a tile is asked for, for [note]. */
    fun asked(): Int = synchronized(lock) { returns }

    /** Notes that the tile asked for at [asked] was not answered as it would be with a connection. */
    fun note(asked: Int) = synchronized(lock) {
        earliestMissing = minOf(asked, earliestMissing ?: asked)
        update()
    }

    fun connectionCameBack() = synchronized(lock) {
        returns++
        update()
    }

    private fun update() {
        due.value = earliestMissing?.let { it < returns } == true
    }
}

/**
 * What the relief drawn now is missing. Its tiles are asked for by URL and by providers its layers
 * make, so they find their set here; the live map puts a new one in with each new set of relief
 * sources, before those ask for anything.
 */
@Singleton
internal class MissingReliefTiles @Inject constructor() {
    @Volatile
    var live = MissingMapTiles()
}
