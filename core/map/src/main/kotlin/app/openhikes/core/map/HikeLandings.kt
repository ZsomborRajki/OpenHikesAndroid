package app.openhikes.core.map

import app.openhikes.core.model.HikeSummary

/**
 * Where a hike lands that was asked for on one screen and is ready only later, when the hiker may
 * be on another: it opens on the map if [MapFocusGate] says they chose nothing else since, and is
 * otherwise said in a notice with an Open action, leaving what they chose in front of them.
 *
 * The seam lets any feature hand such a hike over: the library, which imports GPX files, owns the
 * one place that opens or says them, whatever screen is up.
 */
interface HikeLandings {
    /** The hiker asks for a hike now, a newer choice than any before; see [MapFocusGate.claim]. */
    fun claim(): MapFocusToken

    /** Whether they chose nothing else since [focus], so its hike may still open; see [MapFocusGate.holds]. */
    fun holds(focus: MapFocusToken): Boolean

    /** Opens [hike], asked for at [focus], or says it is there. */
    fun land(focus: MapFocusToken, hike: HikeSummary)
}
