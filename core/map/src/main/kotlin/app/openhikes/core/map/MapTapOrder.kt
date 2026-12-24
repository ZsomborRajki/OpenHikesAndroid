package app.openhikes.core.map

import android.os.SystemClock

/**
 * Which came first, a tap on the map or a tap on a photo pin.
 *
 * MapLibre holds a touch tap back until no second one can make it a double tap, about 300 ms, while
 * a pin answers at once. A hiker who misses a pin and taps again on it would see the first tap arrive
 * second and close the preview the second one just opened, or open a trail under it. That older tap is
 * dropped: the hiker has already moved on from it. Both times are the uptime Android stamps on touches.
 */
internal class MapTapOrder(private val uptimeMillis: () -> Long = SystemClock::uptimeMillis) {
    private var photoPinTappedAt = 0L

    fun onPhotoPinTapped() {
        photoPinTappedAt = uptimeMillis()
    }

    /** Whether a map tap made at [mapTappedAt] was followed by one on a photo pin before it arrived. */
    fun isOvertaken(mapTappedAt: Long): Boolean = mapTappedAt < photoPinTappedAt
}
