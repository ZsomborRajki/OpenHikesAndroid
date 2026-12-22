package app.openhikes.core.testing.android

import app.openhikes.core.map.HikeLandings
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapFocusToken
import app.openhikes.core.model.HikeSummary

/**
 * [HikeLandings] over a real [MapFocusGate], keeping each hike handed over in [landed]. The hiker
 * goes on to something else when the test calls [MapFocusGate.noteChoice] on [gate].
 */
class FakeHikeLandings(val gate: MapFocusGate = MapFocusGate()) : HikeLandings {
    val landed = mutableListOf<HikeSummary>()

    override fun claim(): MapFocusToken = gate.claim(underWay = null)

    override fun holds(focus: MapFocusToken): Boolean = gate.holds(focus, underWay = null)

    override fun land(focus: MapFocusToken, hike: HikeSummary) {
        landed += hike
    }
}
