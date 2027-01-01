package app.openhikes.core.model

import kotlin.math.abs

/**
 * Activity kind competing for the single live-update notification slot.
 */
enum class LiveUpdateKind {
    RECORDING,
    FOLLOWING
}

/**
 * High-level run state rendered inside a Live Update notification.
 */
enum class LiveUpdateRunState {
    FINDING_GPS,
    RECORDING,
    AUTO_PAUSED,
    PAUSED,

    /** A recording or a walk that waits, and goes on by itself, because Location is switched off on the phone. */
    LOCATION_OFF,
    SAVING,
    FOLLOWING,

    /**
     * At the armed trail, reached while OpenHikes was closed, waiting for the hiker to set off
     * along it before following starts ([ArrivalConfirmation]). No walk yet, so no figures.
     */
    NEAR_TRAIL
}

/**
 * Identifies the exact outing a notification action (Pause, Resume, Not Now) was built for, so a
 * delayed tap after the outing ended or changed never affects a newer activity.
 */
sealed interface LiveUpdateActionTarget {
    data class Recording(val sessionId: String) : LiveUpdateActionTarget

    /**
     * A trail walk, pinned by its durable [walkId] as well as its trail and start time: two walks of
     * one trail can share a start time once the clock is set back.
     */
    data class Walk(val hikeId: HikeId, val startedAtEpochMillis: Long, val walkId: String) :
        LiveUpdateActionTarget {
        val walkKey: AskedWalkKey
            get() = AskedWalkKey(hikeId, startedAtEpochMillis)
    }

    data class Arrival(val hikeId: HikeId, val arrivalId: String) : LiveUpdateActionTarget
}

/**
 * Normalized Live Update payload shared between recording and trail following.
 */
data class LiveUpdatePayload(
    val kind: LiveUpdateKind,
    val sessionId: String,
    val title: String,
    val runState: LiveUpdateRunState,
    val distanceMeters: Double,
    val elevationGainMeters: Double? = null,
    val timerStartEpochMillis: Long? = null,
    val isOnRoute: Boolean = true,
    val progressPercent: Int? = null,
    val remainingSeconds: Double? = null,
    val hikeId: String? = null,
    val actionTarget: LiveUpdateActionTarget? = defaultActionTarget(kind, sessionId)
) {
    /** The start of the stopwatch the notification shows, or `null` while the outing shows none, as when paused. */
    val stopwatchStartEpochMillis: Long?
        get() = timerStartEpochMillis.takeIf {
            runState == LiveUpdateRunState.RECORDING || runState == LiveUpdateRunState.FOLLOWING
        }

    companion object {
        const val PENDING_SESSION_ID = "pending"

        private fun defaultActionTarget(kind: LiveUpdateKind, sessionId: String): LiveUpdateActionTarget? =
            if (kind == LiveUpdateKind.RECORDING && sessionId.isNotBlank() && sessionId != PENDING_SESSION_ID) {
                LiveUpdateActionTarget.Recording(sessionId)
            } else {
                null
            }
    }
}

/**
 * Outcome of submitting a Live Update payload to [LiveUpdateArbiter].
 */
enum class LiveUpdateDecision {
    POST_IMMEDIATE,
    SUPPRESS
}

/**
 * Pure precedence and rate-limit arbiter for Live Updates:
 * - Recording always outranks trail following.
 * - Routine updates wait at least 20 seconds between posts. They also require a change in progress,
 *   elevation gain, or at least 25 m of distance change.
 * - A new title does not wait either: a paused walk may have no later update to bring it.
 * - Run state, control targets and clock availability change immediately, even without another fix.
 *   Repeated on/off-route changes have a 10 s floor.
 * - So does the start of a stopwatch on show that moved by [MINIMUM_TIMER_SHIFT_MILLIS] or more. While an outing
 *   runs it moves only when the device's wall clock is changed, and until it is posted Android
 *   draws the stopwatch wrong by the whole change, so it does not wait for the 20 s. One change
 *   costs one post; the few milliseconds between two readings of the clocks cost none.
 *
 * Every `nowElapsedMillis` is the device's elapsed realtime (`OpenHikesClock.monotonicMillis`),
 * never its wall clock: put back an hour, that would hold every update back for the hour.
 */
class LiveUpdateArbiter {
    private var activeRecording: LiveUpdatePayload? = null
    private var activeFollowing: LiveUpdatePayload? = null
    private var displayed: LiveUpdatePayload? = null
    private var lastPostedAtMillis: Long? = null
    private var lastRouteFlipAtMillis: Long? = null

    val activeKind: LiveUpdateKind?
        get() = when {
            activeRecording != null -> LiveUpdateKind.RECORDING
            activeFollowing != null -> LiveUpdateKind.FOLLOWING
            else -> null
        }

    fun submit(payload: LiveUpdatePayload, nowElapsedMillis: Long): LiveUpdateDecision {
        when (payload.kind) {
            LiveUpdateKind.RECORDING -> activeRecording = payload
            LiveUpdateKind.FOLLOWING -> {
                activeFollowing = payload
                if (activeRecording != null) return LiveUpdateDecision.SUPPRESS
            }
        }
        return evaluateForDisplay(payload, nowElapsedMillis)
    }

    /**
     * Ends [kind] and returns a suppressed lower-priority payload if one should now resume display.
     */
    fun end(kind: LiveUpdateKind, nowElapsedMillis: Long): LiveUpdatePayload? {
        when (kind) {
            LiveUpdateKind.RECORDING -> activeRecording = null
            LiveUpdateKind.FOLLOWING -> activeFollowing = null
        }
        val shouldRestore = displayed?.kind == kind
        val restored = if (shouldRestore) {
            displayed = null
            lastPostedAtMillis = null
            lastRouteFlipAtMillis = null
            activeFollowing?.also { evaluateForDisplay(it, nowElapsedMillis) }
        } else {
            null
        }
        return restored
    }

    private fun evaluateForDisplay(payload: LiveUpdatePayload, nowElapsedMillis: Long): LiveUpdateDecision {
        val previous = displayed
        val isNewSlot = previous == null || previous.kind != payload.kind || previous.sessionId != payload.sessionId
        return when {
            isNewSlot -> {
                recordPost(payload, nowElapsedMillis, routeFlipped = false)
                LiveUpdateDecision.POST_IMMEDIATE
            }
            isIdenticalDisplayState(previous, payload) -> LiveUpdateDecision.SUPPRESS
            else -> evaluateThrottle(previous, payload, nowElapsedMillis)
        }
    }

    private fun evaluateThrottle(
        previous: LiveUpdatePayload,
        payload: LiveUpdatePayload,
        nowElapsedMillis: Long
    ): LiveUpdateDecision {
        val routeFlipped = previous.isOnRoute != payload.isOnRoute
        val bypassesThrottle = previous.runState != payload.runState ||
            previous.actionTarget != payload.actionTarget ||
            previous.title != payload.title ||
            timerChanged(previous, payload) ||
            canPostFlip(routeFlipped, lastRouteFlipAtMillis, nowElapsedMillis)
        val routineUpdateDue = isRoutineUpdateDue(previous, payload, nowElapsedMillis)
        return if (!bypassesThrottle && !routineUpdateDue) {
            LiveUpdateDecision.SUPPRESS
        } else {
            recordPost(payload, nowElapsedMillis, routeFlipped = routeFlipped)
            LiveUpdateDecision.POST_IMMEDIATE
        }
    }

    private fun canPostFlip(flipped: Boolean, lastFlipAtMillis: Long?, nowElapsedMillis: Long): Boolean =
        flipped && (lastFlipAtMillis == null || (nowElapsedMillis - lastFlipAtMillis) >= MINIMUM_FLIP_INTERVAL_MILLIS)

    private fun isRoutineUpdateDue(
        previous: LiveUpdatePayload,
        next: LiveUpdatePayload,
        nowElapsedMillis: Long
    ): Boolean {
        val lastPost = lastPostedAtMillis ?: return true
        val elapsedReady = (nowElapsedMillis - lastPost) >= MINIMUM_UPDATE_INTERVAL_MILLIS
        val distanceDelta = abs(next.distanceMeters - previous.distanceMeters)
        val hasSignificantChange = distanceDelta >= MINIMUM_DISTANCE_DELTA_METERS ||
            next.progressPercent != previous.progressPercent ||
            next.elevationGainMeters != previous.elevationGainMeters
        return elapsedReady && hasSignificantChange
    }

    private fun isIdenticalDisplayState(previous: LiveUpdatePayload, next: LiveUpdatePayload): Boolean =
        !timerChanged(previous, next) &&
            previous.copy(timerStartEpochMillis = next.timerStartEpochMillis) == next

    /** Whether the stopwatch on show appeared, went, or starts from another moment. */
    private fun timerChanged(previous: LiveUpdatePayload, next: LiveUpdatePayload): Boolean {
        val shown = previous.stopwatchStartEpochMillis
        val start = next.stopwatchStartEpochMillis
        return if (shown == null || start == null) shown != start else abs(start - shown) >= MINIMUM_TIMER_SHIFT_MILLIS
    }

    private fun recordPost(payload: LiveUpdatePayload, nowElapsedMillis: Long, routeFlipped: Boolean) {
        displayed = payload
        lastPostedAtMillis = nowElapsedMillis
        if (routeFlipped) lastRouteFlipAtMillis = nowElapsedMillis
    }

    companion object {
        const val MINIMUM_UPDATE_INTERVAL_MILLIS = 20_000L
        const val MINIMUM_FLIP_INTERVAL_MILLIS = 10_000L
        const val MINIMUM_DISTANCE_DELTA_METERS = 25.0

        /** Far above rounding, and no more than a stopwatch can be off without misleading a hiker. */
        const val MINIMUM_TIMER_SHIFT_MILLIS = 2_000L
    }
}
