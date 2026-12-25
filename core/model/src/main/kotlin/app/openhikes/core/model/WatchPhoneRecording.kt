package app.openhikes.core.model

import kotlin.math.max

/**
 * What the phone's recorder is doing, as a paired watch draws it.
 *
 * One recording has one owner: the device that started it. A phone recording stays the phone's,
 * and the watch is one more surface on it beside the Live Update, the Quick Settings tile, and the
 * home screen widget. It holds no recording state of its own, reconciles nothing, and recovers
 * nothing.
 */
enum class WatchPhoneRecordingState(val wireKey: String) {
    IDLE("idle"),
    RECORDING("recording"),
    PAUSED("paused");

    val isActive: Boolean
        get() = this != IDLE

    companion object {
        fun fromWireKey(key: String): WatchPhoneRecordingState? = entries.firstOrNull { it.wireKey == key }

        /**
         * Saving, recovering, and a failure the phone has to settle all read as idle. From the wrist
         * there is no running hike to show or drive then, and the reply to a button says why.
         */
        fun fromPhase(phase: RecordingPhase, hasSession: Boolean): WatchPhoneRecordingState = when {
            !hasSession -> IDLE
            phase.isCapturingFixes -> RECORDING
            phase == RecordingPhase.PAUSED -> PAUSED
            else -> IDLE
        }
    }
}

/**
 * The phone's recording, as one reading sent to the watch.
 *
 * The clock is an anchor, not a stream: [elapsedSeconds] is the walk's clock as of the moment the
 * phone read it, and the watch runs it forward itself. A screen fed a stopwatch would need a message
 * a second for six hours; one fed an anchor needs a message only when a figure changes.
 *
 * The phone is the only authority and every reading replaces the one before, so the watch
 * reconciles nothing. [recordingToken] names the recording a reading is of, opaquely: the watch
 * never reads it, only sends it back with a press, so the phone acts on the recording the hiker
 * saw and refuses a press meant for one that has since ended.
 *
 * [updatedAtEpochMillis] is the phone's clock, made to go up with every reading even when that clock
 * is put back. The watch compares it only with other times of the same phone's, never with its
 * own clock. [distanceUnit] says nothing in an idle reading, and is not what the watch draws in once
 * the phone's settings have given it one ([WatchDistanceUnit]). [recordingEnded] marks the idle push
 * after an active reading. An ordinary idle answer does not mark a stop. A watch app from before the
 * mark ignores it and reads an ordinary idle push.
 */
data class WatchPhoneRecording(
    val state: WatchPhoneRecordingState,
    val elapsedSeconds: Double = 0.0,
    val distanceMeters: Double = 0.0,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val trailName: String? = null,
    val isTrailNameStale: Boolean = false,
    val isAutoPaused: Boolean = false,
    val updatedAtEpochMillis: Long,
    val recordingToken: String? = null,
    val recordingEnded: Boolean = false
) {
    val isActive: Boolean
        get() = state.isActive

    /**
     * Whether a hiker would see the same thing on the wrist. The clock is left out on purpose: the
     * watch runs it from the anchor, so an unchanged walk costs no message.
     */
    fun matchesFigures(other: WatchPhoneRecording): Boolean = state == other.state &&
        distanceMeters.toLong() == other.distanceMeters.toLong() &&
        distanceUnit == other.distanceUnit &&
        trailName == other.trailName &&
        isTrailNameStale == other.isTrailNameStale &&
        isAutoPaused == other.isAutoPaused

    /**
     * The reading to hold once this one arrives over [holding]: this one, unless it is older. A push
     * and a button's reply can cross on the way, and the newer of the two is the phone's state now.
     */
    fun reading(holding: WatchPhoneRecording?): WatchPhoneRecording =
        if (holding != null && updatedAtEpochMillis < holding.updatedAtEpochMillis) holding else this

    companion object {
        const val SCHEMA_VERSION = 1

        fun idle(atEpochMillis: Long): WatchPhoneRecording =
            WatchPhoneRecording(state = WatchPhoneRecordingState.IDLE, updatedAtEpochMillis = atEpochMillis)
    }
}

/**
 * A reading the watch holds, stamped with the watch's own monotonic clock when it arrived.
 *
 * The watch's clock and the phone's can disagree, so the stopwatch counts from the arrival on the
 * watch's clock rather than from the phone's [WatchPhoneRecording.updatedAtEpochMillis]. A message
 * takes well under a second on a nearby link, which is below what the clock shows.
 *
 * [heldSinceMonotonicMillis] is when the watch began holding this recording without a break: it
 * carries over while readings of the same recording replace one another, and restarts whenever the
 * held reading was let go (the phone went out of reach, its reading expired, or it named no or
 * another recording in between). A question asked about the recording, such as Stop's, is still
 * the one the hiker answered only while this instant is unchanged, even if nothing on screen saw
 * the break. A break needs at least one message or timer in between, and the monotonic clock
 * keeps running across the watch app's process restarts, so a new hold never starts at the instant
 * an earlier one did.
 */
data class HeldPhoneRecording(
    val recording: WatchPhoneRecording,
    val receivedAtMonotonicMillis: Long,
    val heldSinceMonotonicMillis: Long = receivedAtMonotonicMillis
) {
    /** The walk's clock at [nowMonotonicMillis]. It runs only while the phone is recording. */
    fun elapsedSecondsAt(nowMonotonicMillis: Long): Double = if (recording.state ==
        WatchPhoneRecordingState.RECORDING
    ) {
        recording.elapsedSeconds + max(0L, nowMonotonicMillis - receivedAtMonotonicMillis) / MILLIS_PER_SECOND
    } else {
        recording.elapsedSeconds
    }

    /**
     * The monotonic instant the stopwatch counts from, or `null` while paused: a paused walk shows
     * a still number, never a running one.
     */
    val clockAnchorMonotonicMillis: Long?
        get() = if (recording.state == WatchPhoneRecordingState.RECORDING) {
            receivedAtMonotonicMillis - (recording.elapsedSeconds * MILLIS_PER_SECOND).toLong()
        } else {
            null
        }

    /**
     * Whether the phone has gone quiet for longer than its keepalive allows. A phone that stopped
     * talking mid-hike (its app was killed, or it walked off with someone else) must not leave a
     * stopwatch running on the wrist.
     */
    fun isExpiredAt(nowMonotonicMillis: Long): Boolean = millisUntilExpiryAt(nowMonotonicMillis) <= 0L

    /** How much longer this reading is believed, for a surface that has to say so ahead of time. */
    fun millisUntilExpiryAt(nowMonotonicMillis: Long): Long =
        receivedAtMonotonicMillis + EXPIRY_MILLIS - nowMonotonicMillis

    companion object {
        private const val MILLIS_PER_SECOND = 1000.0

        /** Two missed keepalives and some slack. */
        const val EXPIRY_MILLIS: Long = WatchMirrorPublication.KEEPALIVE_MILLIS * 2 + 60_000L
    }
}
