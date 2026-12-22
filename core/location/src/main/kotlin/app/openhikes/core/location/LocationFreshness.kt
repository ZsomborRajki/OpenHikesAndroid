package app.openhikes.core.location

import android.location.Location

/**
 * When a platform fix still says where the hiker is now. The platform's last known location can be
 * hours old; drawing it as live, or opening the map on it, would put the hiker where they stood
 * long ago.
 */
internal object LocationFreshness {
    /**
     * Oldest fix still taken as the hiker's position: at walking pace about 40 m, inside the
     * accuracy ring of a typical fused fix.
     */
    const val MAX_FIX_AGE_MILLIS = 30_000L

    /**
     * Age is measured on the elapsed-realtime clock the fix was stamped with, which a wall-clock
     * change or a time-zone switch on the trail cannot move. Fixes that reach the engines are aged
     * the same way, on the hike clock ([app.openhikes.core.common.HikeClock]).
     */
    fun isFresh(location: Location): Boolean = location.elapsedRealtimeAgeMillis <= MAX_FIX_AGE_MILLIS
}
