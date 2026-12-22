package app.openhikes.core.model

import kotlin.math.abs

/**
 * The last time the watch face was asked to draw a glance again, and so when it is worth asking next.
 *
 * Android asks apps to stay above five minutes between two such requests on average, and iOS budgets
 * them the same way, so a request per fix is out of the question:
 *
 * - **A change of state goes at once**: started, paused, resumed, ended, another device, trail or
 *   unit. That is what the hiker looks at the wrist to see.
 * - **So does a clock that no longer agrees** with the one the face runs by itself: another recording
 *   took the place of the one shown, or the watch's own clock was set.
 * - **A distance goes** once it has moved [MINIMUM_DISTANCE_METERS], [MINIMUM_INTERVAL_MILLIS] after
 *   the last request.
 * - **An unchanged glance goes again** well before it would end on the face
 *   ([WatchGlance.validForMillis]), if it is now good for longer, and no sooner than a distance.
 * - **A request close on another goes once more** ([isCloseOnAnother]), [SETTLE_MILLIS] later. The
 *   answers to the two may reach the system in either order (on Android 16 the library fetches and
 *   sends each on threads of its own), so the older one could stay: a hike just stopped would stand
 *   there as paused. The one more has no other near it, so the last word is the newest.
 *
 * Times are the watch's monotonic clock; [wallAheadMillis] is how far its wall clock is ahead of that,
 * because the face counts by the wall clock.
 */
data class WatchGlanceAsk(
    val glance: WatchGlance,
    val atMonotonicMillis: Long,
    val wallAheadMillis: Long,
    val isCloseOnAnother: Boolean = false
) {
    /** The request made now for [next], after this one. */
    fun followedBy(next: WatchGlance, nowMonotonicMillis: Long, nowWallAheadMillis: Long): WatchGlanceAsk =
        WatchGlanceAsk(
            glance = next,
            atMonotonicMillis = nowMonotonicMillis,
            wallAheadMillis = nowWallAheadMillis,
            isCloseOnAnother = nowMonotonicMillis - atMonotonicMillis < SETTLE_MILLIS
        )

    /**
     * How long until the face should be asked again with [next] as the glance now: `0` at once, `null`
     * not before something changes.
     */
    fun millisUntilNext(next: WatchGlance, nowMonotonicMillis: Long, nowWallAheadMillis: Long): Long? {
        val passed = nowMonotonicMillis - atMonotonicMillis
        val clockWasSet = abs(nowWallAheadMillis - wallAheadMillis) >= CLOCK_TOLERANCE_MILLIS
        if (clockWasSet || !next.continues(passed)) return 0L
        val figures = MINIMUM_INTERVAL_MILLIS.takeIf { next.hasMoved() }
        val settled = SETTLE_MILLIS.takeIf { isCloseOnAnother }
        val due = listOfNotNull(settled, figures, renewalAfterMillis(next, passed)).minOrNull()
        return due?.let { (it - passed).coerceAtLeast(0L) }
    }

    /**
     * The watch's own hike is good for longer whenever it is looked at. The phone's is only once it has
     * been heard from again: a reading that nothing replaced ends on the face when it always would have.
     */
    private fun renewalAfterMillis(next: WatchGlance, passed: Long): Long? {
        val shownFor = glance.validForMillis
        val nextFor = next.validForMillis
        if (shownFor == null || nextFor == null) return null
        val isPhones = next is WatchGlance.Recording && next.isOnPhone
        val isGoodForLonger = !isPhones || passed + nextFor > shownFor
        val renewal = maxOf(MINIMUM_INTERVAL_MILLIS, shownFor * RENEWAL_NUMERATOR / RENEWAL_DENOMINATOR)
        return renewal.takeIf { isGoodForLonger }
    }

    /** Whether the glance shown is still this one, but for figures that have moved since. */
    private fun WatchGlance.continues(passed: Long): Boolean {
        val shown = glance
        return when (this) {
            is WatchGlance.Recording ->
                shown is WatchGlance.Recording &&
                    isOnPhone == shown.isOnPhone &&
                    phase == shown.phase &&
                    distanceUnit == shown.distanceUnit &&
                    abs(elapsedMillis - shown.elapsedAfter(passed)) < CLOCK_TOLERANCE_MILLIS
            is WatchGlance.Following ->
                shown is WatchGlance.Following && hikeId == shown.hikeId && distanceUnit == shown.distanceUnit
            is WatchGlance.Waiting, WatchGlance.Idle -> this == shown
        }
    }

    private fun WatchGlance.Recording.elapsedAfter(passed: Long): Long =
        if (phase.isClockRunning) elapsedMillis + passed else elapsedMillis

    private fun WatchGlance.hasMoved(): Boolean {
        val shown = glance
        val meters = when {
            this is WatchGlance.Recording && shown is WatchGlance.Recording -> distanceMeters - shown.distanceMeters
            this is WatchGlance.Following && shown is WatchGlance.Following -> metersLeft - shown.metersLeft
            else -> 0.0
        }
        return abs(meters) >= MINIMUM_DISTANCE_METERS
    }

    companion object {
        /** How far a distance has to move before it is drawn again, as on iOS. */
        const val MINIMUM_DISTANCE_METERS: Double = 250.0

        /** Android's limit on requests from the app, on average. */
        const val MINIMUM_INTERVAL_MILLIS: Long = 5 * 60_000L

        /** The face shows whole minutes. */
        const val CLOCK_TOLERANCE_MILLIS: Long = 30_000L

        /**
         * Longer than any answer is on its way: the figures are read as it is sent, however long the
         * provider took until then.
         */
        const val SETTLE_MILLIS: Long = 10_000L

        /**
         * Two fifths of the time a glance is good for, so that an alarm Android rings late still
         * comes in time. For the phone's, [MINIMUM_INTERVAL_MILLIS] is later than that: its five
         * minutes between two readings, of which one may be missed.
         */
        private const val RENEWAL_NUMERATOR = 2
        private const val RENEWAL_DENOMINATOR = 5
    }
}
