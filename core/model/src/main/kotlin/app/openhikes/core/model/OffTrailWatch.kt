package app.openhikes.core.model

import kotlin.math.max

/**
 * Thresholds for off-trail departure warnings and paused-walk movement reminders.
 */
object OffTrailPolicy {
    const val OFF_TRAIL_METERS = HikeReminderPolicy.OFF_TRAIL_METERS
    const val OFF_TRAIL_DWELL_MILLIS = HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS
    const val ON_TRAIL_AGAIN_METERS = HikeReminderPolicy.ON_TRAIL_AGAIN_METERS
    const val PARK_JUNCTION_FEED_METERS = 1_000.0

    const val PAUSE_AWAY_METERS = HikeReminderPolicy.AWAY_METERS
    const val PAUSE_PACE_METERS = HikeReminderPolicy.PACE_METERS
    const val PAUSE_PACE_WINDOW_MILLIS = HikeReminderPolicy.PACE_WINDOW_MILLIS
    const val PAUSE_QUIET_FOR_MILLIS = HikeReminderPolicy.QUIET_FOR_MILLIS
    const val PAUSE_MAXIMUM_REMINDERS = HikeReminderPolicy.MAXIMUM_REMINDERS
}

/**
 * Stateful departure detector for an active followed walk:
 * reports once per committed departure (> 150 m off route for >= 2 minutes), and re-arms only
 * after returning within the follow threshold (<= 75 m). Unmatched (`null`) observations are ignored.
 */
data class OffTrailWatch(private val departedAtEpochMillis: Long? = null, private val hasReported: Boolean = false) {
    val isOffTrail: Boolean
        get() = departedAtEpochMillis != null

    fun observe(offRouteMeters: Double?, atEpochMillis: Long): Pair<OffTrailWatch, Boolean> = when {
        offRouteMeters == null || !offRouteMeters.isFinite() -> this to false
        offRouteMeters <= OffTrailPolicy.ON_TRAIL_AGAIN_METERS -> OffTrailWatch() to false
        offRouteMeters <= OffTrailPolicy.OFF_TRAIL_METERS -> this to false
        departedAtEpochMillis == null -> copy(departedAtEpochMillis = atEpochMillis) to false
        hasReported -> this to false
        (atEpochMillis - departedAtEpochMillis) < OffTrailPolicy.OFF_TRAIL_DWELL_MILLIS -> this to false
        else -> copy(hasReported = true) to true
    }

    /**
     * Retracts a reported departure after a refused notification post while keeping dwell intact
     * so the next eligible fix or foreground check can report it again.
     */
    fun retractReport(): OffTrailWatch = copy(hasReported = false)

    fun reset(): OffTrailWatch = OffTrailWatch()
}

/**
 * Detects sustained displacement from a pause anchor (500 m net or 250 m inside 2 minutes),
 * capped at 3 reminders with a 15-minute quiet floor between attempts.
 *
 * Separating earning ([observe]) from spending ([spend] / [spendReminder]) ensures refused
 * permissions or refused notification posts preserve both allowance and distance baseline,
 * while [refund] replays any readings taken while a refused post was in flight.
 */
data class PausedMovementWatch(
    private val baselineMeters: Double = 0.0,
    private val samples: List<Sample> = emptyList(),
    val lastObservedAtEpochMillis: Long? = null,
    val remindersSent: Int = 0,
    private val quietSinceEpochMillis: Long? = null,
    val owedMeters: Double? = null,
    private val droppedAfterEpochMillis: Long? = null
) {
    data class Sample(val awayMeters: Double, val atEpochMillis: Long)

    /**
     * Snapshot captured by [spend] so a refused notification post can roll back the allowance
     * spend via [refund] without losing subsequent observations.
     */
    data class Spending(val meters: Double, val before: PausedMovementWatch, val remindersSent: Int)

    val isSpent: Boolean
        get() = remindersSent >= OffTrailPolicy.PAUSE_MAXIMUM_REMINDERS

    fun observe(awayMeters: Double, atEpochMillis: Long): Pair<PausedMovementWatch, Boolean> {
        val ignored = !awayMeters.isFinite() ||
            (lastObservedAtEpochMillis != null && atEpochMillis <= lastObservedAtEpochMillis)
        if (ignored) return this to false
        val activeSamples = samples.filter {
            (atEpochMillis - it.atEpochMillis) <= OffTrailPolicy.PAUSE_PACE_WINDOW_MILLIS
        }
        val oldest = activeSamples.firstOrNull()
        val nextSamples = activeSamples + Sample(awayMeters = awayMeters, atEpochMillis = atEpochMillis)
        val traveled = awayMeters - baselineMeters
        val burst = oldest?.let { awayMeters - it.awayMeters } ?: 0.0
        val qualifies = !isSpent &&
            (traveled >= OffTrailPolicy.PAUSE_AWAY_METERS || burst >= OffTrailPolicy.PAUSE_PACE_METERS)
        val inQuietPeriod = quietSinceEpochMillis != null &&
            (atEpochMillis - quietSinceEpochMillis) < OffTrailPolicy.PAUSE_QUIET_FOR_MILLIS

        return when {
            !qualifies -> copy(
                samples = nextSamples,
                lastObservedAtEpochMillis = atEpochMillis,
                owedMeters = null
            ) to false
            inQuietPeriod -> copy(
                samples = nextSamples,
                lastObservedAtEpochMillis = atEpochMillis,
                owedMeters = if (owedMeters != null) awayMeters else null
            ) to false
            else -> copy(
                samples = nextSamples,
                lastObservedAtEpochMillis = atEpochMillis,
                quietSinceEpochMillis = atEpochMillis,
                owedMeters = awayMeters
            ) to true
        }
    }

    fun spendReminder(atEpochMillis: Long): Pair<PausedMovementWatch, Double?> {
        val owed = owedMeters ?: return this to null
        val nextQuiet = max(quietSinceEpochMillis ?: atEpochMillis, atEpochMillis)
        return copy(
            baselineMeters = owed,
            samples = emptyList(),
            remindersSent = remindersSent + 1,
            quietSinceEpochMillis = nextQuiet,
            owedMeters = null,
            droppedAfterEpochMillis = null
        ) to owed
    }

    /**
     * Spends the currently owed reminder while returning a [Spending] receipt for [refund].
     */
    fun spend(atEpochMillis: Long): Pair<PausedMovementWatch, Spending?> {
        val before = this
        val (spent, meters) = spendReminder(atEpochMillis)
        return if (meters == null) {
            this to null
        } else {
            spent to Spending(meters = meters, before = before, remindersSent = spent.remindersSent)
        }
    }

    /**
     * Drops any currently owed reminder without spending allowance (for example when a live
     * recording suppresses a paused walk's observations).
     */
    fun dropOwedReminder(): PausedMovementWatch = copy(
        owedMeters = null,
        droppedAfterEpochMillis = lastObservedAtEpochMillis ?: Long.MIN_VALUE
    )

    /**
     * Restores the pre-spend state for a refused notification post and replays every sample
     * observed since that spend (preserving any [dropOwedReminder] call at its original position).
     */
    fun refund(spending: Spending): PausedMovementWatch {
        if (remindersSent != spending.remindersSent) return this
        var restored = spending.before
        val dropMark = droppedAfterEpochMillis
        val dropAt = dropMark?.let { mark ->
            val index = samples.indexOfFirst { it.atEpochMillis > mark }
            if (index >= 0) index else samples.size
        }
        samples.forEachIndexed { index, sample ->
            if (index == dropAt) restored = restored.dropOwedReminder()
            restored = restored.observe(sample.awayMeters, sample.atEpochMillis).first
        }
        if (dropAt == samples.size) restored = restored.dropOwedReminder()
        return restored
    }
}
