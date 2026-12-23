package app.openhikes.feature.trailmaker

import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegRouter
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Owns Trail Maker's sequential leg-routing queue and its [TrailStopNamer], so only one leg route
 * and one stop lookup run at a time without racing main-thread [TrailDraftEngine] mutations, and a
 * leg that lands lets the namer look again for the path its stops are on. Each answer is stamped
 * with the coverage it was found over for [TrailDraftCoverageRefresher].
 */
internal class TrailDraftBackgroundQueues(
    private val scope: CoroutineScope,
    private val engine: TrailDraftEngine,
    private val trailLegRouter: TrailLegRouter,
    private val stopNamer: TrailStopNamer,
    private val coverageRefresher: TrailDraftCoverageRefresher,
    private val onRoutingUpdate: () -> Unit
) {
    private var run: RoutingRun? = null

    /** How many legs are asked of the router or still queued for it; see [awaitRoutingSettled]. */
    private val inFlightCount = MutableStateFlow(0)

    fun resolveLegs(retryingRefusals: Boolean) {
        val mode = engine.travelMode
        val routes = trailLegRouter.supportsMode(mode)
        val pending = if (routes) engine.legsAwaitingRoutes(retryingRefusals) else emptyList()
        // A leg kept from before an area finished downloading, while the drawing could not change.
        coverageRefresher.refresh(coverageChanged = false)
        if (pending.isEmpty()) return
        engine.beginRouting(pending)
        onRoutingUpdate()
        val current = run ?: startRun(mode)
        val asking = pending.filterNot(current.askedAt::containsKey)
        for (ends in asking) current.askedAt[ends] = coverageRefresher.revision
        // Counted before any is sent: one can be answered as it is sent.
        inFlightCount.value = current.askedAt.size
        for (ends in asking) current.legs.trySend(ends)
    }

    fun cancelRouting() {
        coverageRefresher.cancel()
        run?.let {
            it.legs.close()
            it.job?.cancel()
        }
        run = null
        inFlightCount.value = 0
        engine.stopRouting()
    }

    /**
     * Returns once every leg asked of the router has its answer, or routing was cancelled, so a
     * save captures routed legs rather than the straight lines drawn while they were asked.
     */
    suspend fun awaitRoutingSettled() {
        inFlightCount.first { it == 0 }
    }

    /**
     * Stops asking, and flags each leg still without an answer as one the server gave none for: it
     * stays straight until the hiker asks for it again ([resolveLegs] with `retryingRefusals`), or
     * an area that came after it was asked holds its ground.
     */
    fun refuseUnanswered() {
        val askedAt = run?.askedAt?.toMap().orEmpty()
        cancelRouting()
        if (!trailLegRouter.supportsMode(engine.travelMode)) return
        val unanswered = engine.legsAwaitingRoutes(retryingRefusals = false)
        engine.beginRouting(unanswered)
        for (ends in unanswered) {
            engine.applyRoute(ends, TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE)))
            coverageRefresher.answered(ends, askedAt[ends] ?: coverageRefresher.revision)
        }
    }

    fun enqueueUnnamedStops() {
        stopNamer.nameUnnamed(engine.waypoints)
    }

    fun cancelNaming() {
        stopNamer.clear()
    }

    private fun startRun(mode: TrailTravelMode): RoutingRun {
        val started = RoutingRun()
        run = started
        started.job = scope.launch {
            for (ends in started.legs) {
                val stillWaiting = engine.legs.any { it.ends == ends && it.snap.isRouting }
                if (!stillWaiting || engine.travelMode != mode) {
                    started.askedAt.remove(ends)
                } else {
                    val askedAt = coverageRefresher.revision
                    started.askedAt[ends] = askedAt
                    val routed = try {
                        trailLegRouter.route(ends, mode)
                    } finally {
                        started.askedAt.remove(ends)
                    }
                    // An answer for a mode the hiker has since left never lands on the new mode's legs.
                    if (engine.travelMode == mode) {
                        if (routed != null) {
                            engine.applyRoute(ends, routed)
                            coverageRefresher.answered(ends, askedAt)
                            stopNamer.lookAgainForTrails(engine.waypoints, ends)
                        } else {
                            engine.abandonRouting(ends)
                        }
                        onRoutingUpdate()
                        // Found over the graph as it was before an area finished downloading.
                        if (askedAt != coverageRefresher.revision) coverageRefresher.refresh(coverageChanged = false)
                    }
                }
                // Counted only once the leg's answer is on the drawing.
                inFlightCount.value = started.askedAt.size
            }
        }
        return started
    }

    /**
     * One consumer of [legs] and what it still owes. A run that was cancelled can take a while to
     * end, when its last request is still finishing off the main thread, so it keeps its own books:
     * the same legs may be asked of the next run by then.
     */
    private class RoutingRun {
        val legs = Channel<TrailLegEnds>(Channel.UNLIMITED)
        var job: Job? = null

        /** Each leg not answered yet, with the coverage revision it was queued, then asked, at. */
        val askedAt = HashMap<TrailLegEnds, Long>()
    }
}
