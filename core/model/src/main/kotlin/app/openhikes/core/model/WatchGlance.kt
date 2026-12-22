package app.openhikes.core.model

/**
 * Which of the things that can go on at once a glance at the watch is about. The one order for the
 * surfaces outside the watch's app (its tile, its watch face complication), so they never disagree.
 *
 * That a phone recording outranks the watch's own is about starting: the watch does not start one
 * while the phone records. The phone knows nothing of the watch's and may start its own meanwhile.
 * With both under way the watch shows its own first, in its app too and as on iOS: it can be paused
 * and stopped nowhere else, and the phone's can on the phone.
 */
object WatchGlanceOrder {
    /**
     * The first that is there, or `null` with nothing under way:
     *
     * 1. the hike this watch records;
     * 2. the hike the phone records;
     * 3. the trail followed on this watch, since a recording outranks following a trail;
     * 4. a hike of this watch's that waits on the hiker (interrupted, unreadable, or not saved),
     *    which nothing happens to meanwhile.
     */
    fun <T : Any> first(watchRecording: T?, phoneRecording: T?, watchFollow: T?, waitingHike: T?): T? =
        watchRecording ?: phoneRecording ?: watchFollow ?: waitingHike
}

/** What a recording does, as a glance tells it. */
enum class WatchGlancePhase {
    RECORDING,
    PAUSED,

    /** The watch's own hike paused itself, and resumes as the hiker walks on. */
    AUTO_PAUSED;

    val isClockRunning: Boolean
        get() = this == RECORDING
}

/**
 * The hike under way as the watch face shows it: figures and a state. Nothing that says where the
 * hiker is or which trail it is reaches the face, because it can be another developer's.
 */
sealed interface WatchGlance {
    /**
     * How long this may stay on the watch face with nothing newer from the app, or `null` when it
     * stays true until something changes. The face keeps what it was given when the app's process
     * dies, so whatever could go on without the app has an end.
     */
    val validForMillis: Long?

    /** Nothing under way: a way into the app. */
    data object Idle : WatchGlance {
        override val validForMillis: Long? = null
    }

    /** The hike this watch or the phone records, whose clock reads [elapsedMillis] now. */
    data class Recording(
        val isOnPhone: Boolean,
        val phase: WatchGlancePhase,
        val elapsedMillis: Long,
        val distanceMeters: Double,
        val distanceUnit: DistanceUnit,
        override val validForMillis: Long
    ) : WatchGlance

    /**
     * The trail followed on this watch. [hikeId] only tells one trail from the next when the hiker
     * changes over ([WatchGlanceAsk]); it is never handed to the watch face.
     */
    data class Following(
        val hikeId: String,
        val metersLeft: Double,
        val coveredFraction: Double,
        val distanceUnit: DistanceUnit
    ) : WatchGlance {
        override val validForMillis: Long = UNDER_WAY_VALID_MILLIS
    }

    /** A hike of this watch's that waits on the hiker. It is on the watch's disk, app or no app. */
    data class Waiting(
        val isUnsaved: Boolean,
        val distanceMeters: Double? = null,
        val distanceUnit: DistanceUnit = DistanceUnit.METRIC
    ) : WatchGlance {
        override val validForMillis: Long? = null
    }

    companion object {
        /**
         * For what this watch does itself. Renewed well before ([WatchGlanceAsk]) for as long as the
         * app lives, so it only ends for a hike whose app died without a word.
         */
        const val UNDER_WAY_VALID_MILLIS: Long = 30 * 60_000L

        /**
         * For this watch's own hike while paused. No clock runs on a paused hike, and nothing wakes
         * the watch to renew it, so it may stand as long as iOS lets any glance stand.
         */
        const val PAUSED_VALID_MILLIS: Long = 6 * 60 * 60_000L

        /** How long the watch's own recording may stand in [phase]. */
        fun ownValidForMillis(phase: WatchGlancePhase): Long =
            if (phase.isClockRunning) UNDER_WAY_VALID_MILLIS else PAUSED_VALID_MILLIS
    }
}
