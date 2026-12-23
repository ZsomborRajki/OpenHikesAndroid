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
    private var routingChannel: Channel<TrailLegEnds>? = null
    private var routingJob: Job? = null
    private val legsInFlight = HashSet<TrailLegEnds>()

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
        val asking = pending.filter { legsInFlight.add(it) }
        inFlightCount.value = legsInFlight.size
        if (asking.isNotEmpty()) {
            val channel = routingChannel ?: startRoutingConsumer(mode)
            for (ends in asking) channel.trySend(ends)
        }
    }

    fun cancelRouting() {
        coverageRefresher.cancel()
        routingChannel?.close()
        routingChannel = null
        routingJob?.cancel()
        routingJob = null
        legsInFlight.clear()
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
     * stays straight until the hiker asks for it again ([resolveLegs] with `retryingRefusals`).
     */
    fun refuseUnanswered() {
        cancelRouting()
        if (!trailLegRouter.supportsMode(engine.travelMode)) return
        val unanswered = engine.legsAwaitingRoutes(retryingRefusals = false)
        engine.beginRouting(unanswered)
        for (ends in unanswered) {
            engine.applyRoute(ends, TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE)))
        }
    }

    fun enqueueUnnamedStops() {
        stopNamer.nameUnnamed(engine.waypoints)
    }

    fun cancelNaming() {
        stopNamer.clear()
    }

    private fun startRoutingConsumer(mode: TrailTravelMode): Channel<TrailLegEnds> {
        val channel = Channel<TrailLegEnds>(Channel.UNLIMITED)
        routingChannel = channel
        routingJob = scope.launch {
            for (ends in channel) {
                val stillWaiting = engine.legs.any { it.ends == ends && it.snap.isRouting }
                if (!stillWaiting || engine.travelMode != mode) {
                    legsInFlight.remove(ends)
                } else {
                    val askedAt = coverageRefresher.revision
                    val routed = try {
                        trailLegRouter.route(ends, mode)
                    } finally {
                        legsInFlight.remove(ends)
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
                inFlightCount.value = legsInFlight.size
            }
        }
        return channel
    }
}
