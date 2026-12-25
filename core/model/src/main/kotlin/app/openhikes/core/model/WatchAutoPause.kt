package app.openhikes.core.model

/**
 * When a walk the watch records alone pauses by itself and when it resumes: the phone's own rule
 * ([AutoPauseWatch]) with the phone's own limits ([AutoPausePolicy]), fed as the phone feeds it, so
 * the same walk breaks at the same places on either device.
 *
 * While recording, every fix that is current is shown to the rule, whether or not the walk keeps it
 * ([observe]), and the rule is asked again at [decisionEpochMillis] ([tick]), for a stop where GPS
 * then goes quiet. While paused by itself, fixes are held rather than recorded ([hold]). The rule
 * calls a departure only once the hiker is well away, and dates it from their first step outward,
 * so the held fixes since then are the ground they walked meanwhile, to be recorded in their turn.
 *
 * The rule is given no motion and no height, as on iOS: the watch app reads no motion sensor, and
 * the height a watch's GPS gives is as rough as the phone's, which the phone keeps from it too.
 * Holds no clock and touches nothing; one instance serves one recording at a time.
 */
class WatchAutoPause(policy: AutoPausePolicy = AutoPausePolicy.Standard) {
    /** A fix received while paused; it is as old, once recorded, as it was when it came. */
    data class HeldFix(val fix: LocationFix, val receivedAtEpochMillis: Long)

    /** The hiker walked on at [sinceEpochMillis], over the ground of [walkedAway]. */
    data class Departure(val sinceEpochMillis: Long, val walkedAway: List<HeldFix>)

    private val rule = AutoPauseWatch(policy)
    private val held = ArrayDeque<HeldFix>()
    private var departedAtEpochMillis: Long? = null

    /** When a stop that may have begun would be long enough to call, or `null` with none in sight. */
    val decisionEpochMillis: Long?
        get() = rule.decisionEpochMillis

    /**
     * The departure the rule has called, with the ground held since, until [reset]: `null` before it
     * is called, and while recording.
     */
    val departure: Departure?
        get() = departedAtEpochMillis?.let { departedAt ->
            val walkedAway = held.filter { it.fix.timestampEpochMillis >= departedAt }
            Departure(maxOf(departedAt, held.first().fix.timestampEpochMillis), walkedAway)
        }

    /** Shows the rule a fix of a walk recording: when the hiker stopped, once they have, or `null`. */
    fun observe(fix: LocationFix, nowEpochMillis: Long): Long? =
        if (isCurrent(fix, nowEpochMillis)) stoppedSince(rule.observe(fix.forRule())) else null

    /** Asks the rule at [nowEpochMillis] with no new fix: when the hiker stopped, or `null`. */
    fun tick(nowEpochMillis: Long): Long? =
        stoppedSince(rule.tick(nowEpochMillis, motion = AutoPauseWatch.Motion.UNKNOWN))

    /**
     * Holds a fix of a walk paused by itself, and answers with the [departure] once the rule calls it.
     * Answers again with every later fix until [reset], for a resume the disk would not take yet.
     * Only the last [AutoPauseWatch.MAXIMUM_HELD_FIXES] fixes are held.
     */
    fun hold(fix: LocationFix, receivedAtEpochMillis: Long): Departure? {
        if (!isCurrent(fix, receivedAtEpochMillis)) return null
        held.addLast(HeldFix(fix, receivedAtEpochMillis))
        while (held.size > AutoPauseWatch.MAXIMUM_HELD_FIXES) held.removeFirst()
        if (departedAtEpochMillis == null) {
            departedAtEpochMillis = (rule.observe(fix.forRule()) as? AutoPauseWatch.Event.Departed)?.sinceEpochMillis
        }
        return departure
    }

    /** Forgets the stop and the fixes held: the walk began, resumed, or was paused another way. */
    fun reset() {
        rule.reset()
        held.clear()
        departedAtEpochMillis = null
    }

    private fun stoppedSince(event: AutoPauseWatch.Event?): Long? =
        (event as? AutoPauseWatch.Event.Stopped)?.sinceEpochMillis

    private fun isCurrent(fix: LocationFix, nowEpochMillis: Long): Boolean = LocationFixPolicy.accepts(
        fix = fix,
        maximumAgeSeconds = LocationFixPolicy.FOREGROUND_MAXIMUM_AGE_SECONDS,
        nowEpochMillis = nowEpochMillis
    )

    private fun LocationFix.forRule() = AutoPauseWatch.Fix(
        latitude = latitude,
        longitude = longitude,
        timestampEpochMillis = timestampEpochMillis,
        horizontalAccuracyMeters = horizontalAccuracyMeters,
        speedMps = speedMps
    )
}
