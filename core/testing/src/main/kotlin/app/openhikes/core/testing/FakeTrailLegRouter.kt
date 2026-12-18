package app.openhikes.core.testing

import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegRouter
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode

/**
 * Pure-JVM deterministic [TrailLegRouter] fake for ViewModel and domain tests.
 *
 * By default it carries the modes Trail Maker offers, as the production router does while its
 * trail graph can be read, and answers every leg with its straight line as a mapped path.
 */
class FakeTrailLegRouter(
    var supportedModes: Set<TrailTravelMode> = TrailTravelMode.offered.toSet(),
    var handler: suspend (TrailLegEnds, TrailTravelMode) -> TrailLegRoute? = { ends, _ ->
        TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
    }
) : TrailLegRouter {
    val requestedLegs = mutableListOf<Pair<TrailLegEnds, TrailTravelMode>>()

    override fun supportsMode(mode: TrailTravelMode): Boolean = supportedModes.contains(mode)

    override suspend fun route(ends: TrailLegEnds, mode: TrailTravelMode): TrailLegRoute? {
        requestedLegs.add(ends to mode)
        return handler(ends, mode)
    }
}
