package app.openhikes.core.location

import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import java.util.concurrent.ConcurrentHashMap

/**
 * The switches of the hiker's that the walk obeys, as they were last stored: *Follow This Trail* for
 * each hike and junction warnings. The walk stores each itself
 * ([TrailWalkController.setAutoFollowEnabled], [TrailWalkController.setJunctionWarningsEnabled]),
 * and serializes downloaded Follow changes through [TrailWalkController.commitSyncedFollow].
 * It records a change here only once stored, under the same lock as
 * the write, one change at a time across every screen. So a choice here is always the value the
 * store holds now, and a write that failed leaves the earlier one in place.
 *
 * The walk also reads these values from the store: in the copy of the hike its screen sends again
 * after each read of it ([TrailWalkController.attachForegroundHike]), and in the settings it
 * observes. A read can be taken before the hiker's change and reach the walk after it: a copy of
 * the hike read while Follow was off, landing after Follow came back on, would stop auto-start and
 * the location feed until the next read came in. So once stored, a choice outranks every read, which
 * can only be as new as it or older. Everything else a read carries is taken as it comes.
 *
 * A hike's choice is forgotten with the hike ([forgetFollow]), so a hike under the same id again, as
 * a restored library can bring one back, starts from what it says. Choices are kept for as long as
 * the process runs, so a copy read before the hiker's change can never undo it, however late; they
 * are never written anywhere, so the next launch starts from the store alone.
 */
internal class HikerChoices(private val generation: (HikeId) -> Long?) {
    private class Follow(val enabled: Boolean, val generation: Long?)

    private val follow = ConcurrentHashMap<HikeId, Follow>()

    @Volatile
    private var junctionWarnings: Boolean? = null

    fun followChanged(hikeId: HikeId, enabled: Boolean, storedGeneration: Long?) {
        follow[hikeId] = Follow(enabled, storedGeneration)
    }

    fun forgetFollow(hikeId: HikeId) {
        follow.remove(hikeId)
    }

    /** [hike] as read, with *Follow This Trail* as the hiker last chose it once the walk was told. */
    fun applyTo(hike: Hike): Hike {
        val chosen = follow[hike.id]?.takeIf { it.generation == generation(hike.id) }?.enabled ?: return hike
        return if (hike.autoFollowEnabled == chosen) hike else hike.copy(autoFollowEnabled = chosen)
    }

    fun junctionWarningsChanged(enabled: Boolean) {
        junctionWarnings = enabled
    }

    /** Whether junction warnings are on: as the hiker last chose once the walk was told, else [read]. */
    fun junctionWarnings(read: Boolean): Boolean = junctionWarnings ?: read
}
