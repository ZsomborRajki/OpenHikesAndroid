package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailGraphCoverage
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegRouter
import app.openhikes.core.model.TrailTravelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Asks the router again for the legs of an open drawing that were drawn without the trail graph
 * (see [TrailDraftEngine.legsDrawnWithoutGraph]) once an area that holds their ground finishes
 * downloading, or is updated.
 *
 * Every leg answer is stamped with the coverage revision it was asked at. When the revision moves
 * on, each such leg is checked against [TrailGraphCoverage.gainedAlong] since its own stamp, so an
 * area elsewhere, or one removed, asks nothing again, and a leg the new area does not reach keeps
 * its line. One leg is asked at a time, and the legs to ask are read again from the drawing after
 * each, so a stop moved meanwhile is never asked about where it was, and a leg that lands from an
 * older graph after the change is checked in turn.
 *
 * An answer lands only while the drawing can change, on the same mode, and on the coverage it was
 * asked for: one found over the graph as it was before a later change is dropped, and the run
 * started by that change asks again. The engine refuses an answer for a leg moved, chosen, or
 * asked anew meanwhile.
 */
@Suppress("LongParameterList")
internal class TrailDraftCoverageRefresher(
    private val scope: CoroutineScope,
    private val engine: TrailDraftEngine,
    private val trailLegRouter: TrailLegRouter,
    private val coverage: TrailGraphCoverage,
    private val canRefresh: () -> Boolean,
    private val onRefreshed: (ends: TrailLegEnds, followsPath: Boolean) -> Unit
) {
    /** What every leg of this drawing was answered at or after; see [answeredAt]. */
    private val openedAt: Long = coverage.revisions.value
    private val answeredAt = HashMap<TrailLegEnds, Long>()
    private var forgottenAt: Long = openedAt
    private var job: Job? = null

    /** The coverage revision now, read before a leg is asked so its answer can be stamped with it. */
    val revision: Long
        get() = coverage.revisions.value

    /** Stamps a leg's answer with the coverage revision it was asked at. */
    fun answered(ends: TrailLegEnds, askedAt: Long) {
        answeredAt[ends] = askedAt
    }

    /**
     * Looks for legs answered over an older coverage and asks again for those a new area reaches.
     * A [coverageChanged] call restarts a run under way, dropping an answer it is still waiting
     * for; any other call leaves a run under way to finish, as it reads the drawing afresh.
     */
    fun refresh(coverageChanged: Boolean) {
        if (!coverageChanged && job?.isActive == true) return
        job?.cancel()
        job = scope.launch { refreshStaleLegs() }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    private suspend fun refreshStaleLegs() {
        var looking = true
        while (looking && canRefresh()) looking = refreshNextStaleLeg()
    }

    /** Asks again for one stale leg, if any is left; returns whether to look for another. */
    private suspend fun refreshNextStaleLeg(): Boolean {
        val revision = coverage.revisions.value
        val mode = engine.travelMode
        if (forgottenAt != revision) {
            forgottenAt = revision
            engine.forgetLegsDrawnWithoutGraph()
        }
        val ends = nextStaleLeg(revision) ?: return false
        val reached = coverage.gainedAlong(ends, sinceRevision = answeredAt[ends] ?: openedAt)
        val route = if (reached && isStill(revision, mode)) trailLegRouter.route(ends, mode) else null
        // Coverage that moved on meanwhile starts a run of its own, which asks again.
        val current = isStill(revision, mode)
        if (current) {
            answeredAt[ends] = revision
            if (route != null && engine.refreshRoute(ends, route)) onRefreshed(ends, route.snap.offersWays)
        }
        return current
    }

    private fun nextStaleLeg(revision: Long): TrailLegEnds? {
        val current = engine.legs.mapTo(HashSet()) { it.ends }
        answeredAt.keys.retainAll(current)
        return engine.legsDrawnWithoutGraph().firstOrNull { (answeredAt[it] ?: openedAt) < revision }
    }

    private fun isStill(revision: Long, mode: TrailTravelMode): Boolean =
        canRefresh() && coverage.revisions.value == revision && engine.travelMode == mode
}
