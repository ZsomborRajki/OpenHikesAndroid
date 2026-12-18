package app.openhikes.core.location

import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import java.util.concurrent.ConcurrentHashMap

/**
 * The switches of the hiker's that the walk obeys, as the walk was told of each change once it was
 * stored: *Follow This Trail* for each hike ([TrailWalkController.onAutoFollowChanged]) and junction
 * warnings ([TrailWalkController.setJunctionWarningsEnabled]).
 *
 * The walk also reads these values from the store: in the copy of the hike its screen sends again
 * after each read of it ([TrailWalkController.attachForegroundHike]), and in the settings it
 * observes. A read can be taken before the hiker's change and reach the walk after it: a copy of
 * the hike read while Follow was off, landing after Follow came back on, would stop auto-start and
 * the location feed until the next read came in. So once told, a choice outranks every read:
 * nothing else changes these switches, and each change is told right after it is stored, so the
 * latest choice told is what the store holds, and a read that says otherwise was taken before it.
 * A read newer than the latest choice told can only be one taken between a newer change's write and
 * its telling, which follows the write at once. Everything else a read carries is taken as it comes.
 *
 * A hike's choice is forgotten with the hike ([forgetFollow]), so a hike under the same id again, as
 * a restored library can bring one back, starts from what it says. Choices are kept for as long as
 * the process runs, so a copy read before the hiker's change can never undo it, however late.
 */
internal class HikerChoices {
    private val follow = ConcurrentHashMap<HikeId, Boolean>()

    @Volatile
    private var junctionWarnings: Boolean? = null

    fun followChanged(hikeId: HikeId, enabled: Boolean) {
        follow[hikeId] = enabled
    }

    fun forgetFollow(hikeId: HikeId) {
        follow.remove(hikeId)
    }

    /** [hike] as read, with *Follow This Trail* as the hiker last chose it once the walk was told. */
    fun applyTo(hike: Hike): Hike {
        val chosen = follow[hike.id] ?: return hike
        return if (hike.autoFollowEnabled == chosen) hike else hike.copy(autoFollowEnabled = chosen)
    }

    fun junctionWarningsChanged(enabled: Boolean) {
        junctionWarnings = enabled
    }

    /** Whether junction warnings are on: as the hiker last chose once the walk was told, else [read]. */
    fun junctionWarnings(read: Boolean): Boolean = junctionWarnings ?: read
}
