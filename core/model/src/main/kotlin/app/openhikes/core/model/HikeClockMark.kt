package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * One moment as the hike clock (`HikeClock` in `:core:common`) and the device read it, written
 * beside a hike under way so a later process carries the same clock on.
 *
 * In the same boot [elapsedRealtimeMillis] says exactly how long ago that was, whatever happened to
 * the wall clock since. After a reboot elapsed realtime started again, so [wallEpochMillis] is all
 * there is to go by; [bootCount] tells the two apart.
 *
 * @property epochMillis the moment on the hike's own clock.
 * @property wallEpochMillis the same moment on the device's wall clock.
 */
@Serializable
data class HikeClockMark(
    val epochMillis: Long,
    val elapsedRealtimeMillis: Long,
    val wallEpochMillis: Long,
    val bootCount: Int
) {
    /** How far the wall clock was ahead of the hike's own: it changes only when the wall clock is changed. */
    val wallAheadMillis: Long
        get() = wallEpochMillis - epochMillis
}
