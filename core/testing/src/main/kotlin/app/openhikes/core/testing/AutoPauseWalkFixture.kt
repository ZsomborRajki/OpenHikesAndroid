package app.openhikes.core.testing

import app.openhikes.core.model.LocationFix

/**
 * One walk with an eight-minute rest in it, a fix every five seconds, for the recorders that pause by
 * themselves: the phone's and the watch's tests each record it, and both must keep exactly
 * [KEPT_SECONDS], so a hike breaks at the same places whichever device recorded it.
 */
object AutoPauseWalkFixture {
    private const val SECONDS_PER_FIX = 5L
    private const val METERS_PER_FIX = 7.0
    private const val METERS_PER_DEGREE = 111_195.0
    private const val FIXES_BEFORE_REST = 24
    private const val FIXES_AT_REST = 96
    private const val FIXES_AFTER_REST = 24

    /** GPS scatter around a hiker sitting still, in meters north and east; enough to look like steps. */
    private val SCATTER = listOf(0 to 0, 4 to 3, -3 to -4, 6 to 5, -5 to -2, 2 to -6, 7 to 4, -6 to 1)

    /** When the rest's break begins: the first fix within the rule's reach of where the hiker sat down. */
    const val PAUSED_AT_SECOND = 105L

    /**
     * When it ends: the last fix still beside where the hiker sat, from which the rule dates the way
     * out, though it was sure of it only some fixes later.
     */
    const val RESUMED_AT_SECOND = 595L

    /** The seconds of the fixes that are the hike; the first of the second leg resumes it. */
    val KEPT_SECONDS: List<Long> =
        (SECONDS_PER_FIX..PAUSED_AT_SECOND step SECONDS_PER_FIX).toList() +
            (
                RESUMED_AT_SECOND..(FIXES_BEFORE_REST + FIXES_AT_REST + FIXES_AFTER_REST) * SECONDS_PER_FIX step
                    SECONDS_PER_FIX
                )

    /** The fixes of the walk by the second each comes at, counted from [startEpochMillis]. */
    fun fixes(startEpochMillis: Long): Map<Long, LocationFix> =
        (1..FIXES_BEFORE_REST + FIXES_AT_REST + FIXES_AFTER_REST).associate { count ->
            val resting = (count - FIXES_BEFORE_REST).coerceIn(0, FIXES_AT_REST)
            val isResting = resting in 1 until FIXES_AT_REST
            val (north, east) = if (isResting) SCATTER[resting % SCATTER.size] else 0 to 0
            val second = count * SECONDS_PER_FIX
            second to LocationFix(
                latitude = 47.0 + ((count - resting) * METERS_PER_FIX + north) / METERS_PER_DEGREE,
                longitude = 19.0 + east / METERS_PER_DEGREE,
                timestampEpochMillis = startEpochMillis + second * 1_000L,
                horizontalAccuracyMeters = 4.0,
                speedMps = if (isResting) 0.0 else METERS_PER_FIX / SECONDS_PER_FIX
            )
        }
}
