package app.openhikes.core.testing

import app.openhikes.core.model.LocationFix

/**
 * One walk with an eight-minute rest in it, a fix every five seconds, for the recorders that pause by
 * themselves: the phone's and the watch's tests each record it, and both must keep exactly
 * [KEPT_SECONDS], so a hike breaks at the same places whichever device recorded it, and say the same
 * [CLIMB_METERS] and [AVERAGE_SPEED_MPS] of it.
 *
 * The walk rises a meter with every fix, then after the rest falls ten and rises again. Its heights
 * dip by two meters now and then, and swing by more while the hiker sits: neither is climbing.
 */
object AutoPauseWalkFixture {
    private const val SECONDS_PER_FIX = 5L
    private const val METERS_PER_FIX = 7.0
    private const val METERS_PER_DEGREE = 111_195.0
    private const val FIXES_BEFORE_REST = 24
    private const val FIXES_AT_REST = 96
    private const val FIXES_AFTER_REST = 24
    private const val START_ELEVATION_METERS = 500.0
    private const val FIXES_DOWN_AFTER_REST = 10
    private const val FIXES_PER_DIP = 4
    private const val DIP_METERS = 2.0

    /** GPS scatter around a hiker sitting still, in meters north and east; enough to look like steps. */
    private val SCATTER = listOf(0 to 0, 4 to 3, -3 to -4, 6 to 5, -5 to -2, 2 to -6, 7 to 4, -6 to 1)

    /** GPS heights around a hiker sitting still, in meters. */
    private val HEIGHT_SCATTER = listOf(0, 5, -6, 4, -5, 6, -4, 0)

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

    /** Twenty meters up to the rest, and fourteen from the lowest point after it to the end. */
    const val CLIMB_METERS = 34.0

    /** 314 meters in the 225 seconds of the two legs. */
    const val AVERAGE_SPEED_MPS = 1.396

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
                elevationMeters = if (isResting) {
                    START_ELEVATION_METERS + FIXES_BEFORE_REST + HEIGHT_SCATTER[resting % HEIGHT_SCATTER.size]
                } else {
                    walkedElevationMeters(count - resting)
                },
                verticalAccuracyMeters = 4.0,
                speedMps = if (isResting) 0.0 else METERS_PER_FIX / SECONDS_PER_FIX
            )
        }

    /** The height after [steps] fixes on foot. */
    private fun walkedElevationMeters(steps: Int): Double {
        val down = (steps - FIXES_BEFORE_REST).coerceIn(0, FIXES_DOWN_AFTER_REST)
        val dip = if (steps < FIXES_BEFORE_REST && steps % FIXES_PER_DIP == 0) DIP_METERS else 0.0
        return START_ELEVATION_METERS + steps - 2 * down - dip
    }
}
