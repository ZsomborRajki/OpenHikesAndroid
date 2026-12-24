package app.openhikes.core.model

/**
 * Thresholds governing every movement, stillness, off-trail, auto-pause, and dusk hike reminder.
 */
object HikeReminderPolicy {
    /** Net displacement from the pause anchor that ends a pause assumption (500 m). */
    const val AWAY_METERS = 500.0

    /** Fast-pace displacement burst (250 m inside 2 minutes -> ~2 m/s). */
    const val PACE_METERS = 250.0
    const val PACE_WINDOW_MILLIS = 120_000L

    /** Minimum quiet period between repeated resume reminders and cap per pause. */
    const val QUIET_FOR_MILLIS = 15L * 60L * 1000L
    const val MAXIMUM_REMINDERS = 3

    /** Continuous stillness duration on a running recording before suggesting Pause (15 min). */
    const val STILL_FOR_MILLIS = 15L * 60L * 1000L

    /** Auto-pause duration from stop onset before asking if the hike is over (30 min). */
    const val AUTO_PAUSED_FOR_MILLIS = 30L * 60L * 1000L

    /** Distance off-route and dwell required before issuing an off-trail warning. */
    const val OFF_TRAIL_METERS = 150.0
    const val OFF_TRAIL_DWELL_MILLIS = 120_000L

    /** Distance back onto the route that re-arms the off-trail warning. */
    const val ON_TRAIL_AGAIN_METERS = RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS

    /** Loosest GPS horizontal accuracy accepted when evaluating paused displacement (200 m). */
    const val MAXIMUM_FIX_ACCURACY_METERS = 200.0
}

/**
 * Notification priority tier distinguishing ground/route/light safety warnings from
 * recording/walk bookkeeping reminders.
 */
enum class HikeReminderUrgency {
    /** High-priority safety warnings (off-trail departure, finishing after civil dusk). */
    HIGH_SAFETY,

    /** Standard bookkeeping reminders (resume paused recording/walk, pause stillness, long auto-pause). */
    STANDARD
}

/**
 * Action button offered directly on eligible reminder notifications.
 */
enum class HikeReminderAction(val wireValue: String) {
    PAUSE("pause"),
    RESUME("resume");

    companion object {
        fun fromWireValue(value: String?): HikeReminderAction? = entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * Stable identifiers, urgency tiers, and action buttons for hike reminders.
 *
 * Each kind owns a fixed [notificationId] so posting a repeat reminder replaces the prior
 * notification of the same kind rather than stacking duplicates.
 */
enum class HikeReminderKind(
    val storageKey: String,
    val notificationId: Int,
    val urgency: HikeReminderUrgency,
    val action: HikeReminderAction?,
    val relevanceScore: Double
) {
    AFTER_DARK(
        storageKey = "afterDark",
        notificationId = 4301,
        urgency = HikeReminderUrgency.HIGH_SAFETY,
        action = null,
        relevanceScore = 0.7
    ),
    LEFT_THE_TRAIL(
        storageKey = "leftTheTrail",
        notificationId = 4302,
        urgency = HikeReminderUrgency.HIGH_SAFETY,
        action = null,
        relevanceScore = 0.8
    ),
    LONG_AUTO_PAUSE(
        storageKey = "longAutoPause",
        notificationId = 4303,
        urgency = HikeReminderUrgency.STANDARD,
        action = null,
        relevanceScore = 0.4
    ),
    PAUSE_RECORDING(
        storageKey = "pauseRecording",
        notificationId = 4304,
        urgency = HikeReminderUrgency.STANDARD,
        action = HikeReminderAction.PAUSE,
        relevanceScore = 0.3
    ),
    RESUME_RECORDING(
        storageKey = "resumeRecording",
        notificationId = 4305,
        urgency = HikeReminderUrgency.STANDARD,
        action = HikeReminderAction.RESUME,
        relevanceScore = 0.5
    ),
    RESUME_WALK(
        storageKey = "resumeWalk",
        notificationId = 4306,
        urgency = HikeReminderUrgency.STANDARD,
        action = HikeReminderAction.RESUME,
        relevanceScore = 0.5
    );

    companion object {
        fun fromStorageKey(key: String?): HikeReminderKind? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * Structured domain facts carried by a [HikeReminder] so presentation and locale formatting stay
 * outside `:core:model`.
 */
sealed interface HikeReminderPayload {
    data class ResumeRecording(val movedMeters: Double, val pausedForMillis: Long) : HikeReminderPayload

    data class ResumeWalk(val hikeId: HikeId?, val trailTitle: String, val movedMeters: Double) : HikeReminderPayload

    data class LeftTheTrail(val hikeId: HikeId?, val trailTitle: String, val offRouteMeters: Double) :
        HikeReminderPayload

    data class AfterDark(
        val hikeId: HikeId?,
        val trailTitle: String,
        val finishAtEpochMillis: Long,
        val civilDuskEpochMillis: Long
    ) : HikeReminderPayload

    /** [isUsingLocation] unless the app was closed underneath the recording, which then reads none. */
    data class LongAutoPause(val pausedForMillis: Long, val isUsingLocation: Boolean = true) : HikeReminderPayload

    data class PauseRecording(val stillForMillis: Long) : HikeReminderPayload
}

/**
 * One hike reminder ready for notification delivery.
 * Its button acts on [target] alone: the recording or walk the reminder is about.
 */
data class HikeReminder(
    val kind: HikeReminderKind,
    val payload: HikeReminderPayload,
    val target: LiveUpdateActionTarget? = null
)
