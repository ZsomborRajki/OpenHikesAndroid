package app.openhikes.core.location

import android.app.Notification
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * The notification [RecordingForegroundService] enters the foreground with. Android wants one at
 * once, so it is built from what the engines say at that moment: the recording, the followed trail,
 * or the arrival being confirmed. [LiveUpdateNotificationController] keeps it up to date from there.
 */
class ServiceStartNotification @Inject constructor(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val notificationController: LiveUpdateNotificationController,
    private val clock: HikeClock,
    private val titleWords: RecordingTitleWords
) {
    fun build(): Notification {
        val state = recordingController.state.value
        val walkSession = trailWalkController.sessionState.value
        val arriving = walkSession.arrivingTrail
        return if (!state.isActive && !walkSession.isWalkActive && arriving != null) {
            nearTrailNotification(arriving)
        } else if (!state.isActive && walkSession.isWalkActive) {
            followingNotification(walkSession)
        } else {
            val stats = recordingController.stats.value
            val title = state.draftTitle
                ?: RecordingTitle.defaultTitle(
                    state.sessionStartedAtEpochMillis ?: clock.now().toEpochMilli(),
                    titleWords
                )
            val sessionId = state.sessionId ?: LiveUpdatePayload.PENDING_SESSION_ID
            val fallbackPayload = state.sessionId?.let { activeSessionId ->
                toFallbackRunState(state)?.let { runState ->
                    LiveUpdatePayload(
                        kind = LiveUpdateKind.RECORDING,
                        sessionId = activeSessionId,
                        title = title,
                        runState = runState,
                        distanceMeters = stats.distanceMeters,
                        elevationGainMeters = stats.elevationGainMeters,
                        averageSpeedMps = stats.averageSpeedMps,
                        timerStartEpochMillis = state.sessionStartedAtEpochMillis?.let(clock::toWallClock),
                        actionTarget = LiveUpdateActionTarget.Recording(activeSessionId)
                    )
                }
            }
            notificationController.buildInitialForegroundNotification(
                title = title,
                sessionId = sessionId,
                fallbackPayload = fallbackPayload
            )
        }
    }

    private fun followingNotification(walkSession: TrailWalkSessionState): Notification {
        val walkProgress = trailWalkController.progressState.value
        val hikeId = walkSession.walkedHikeId?.value
        val walkKey = walkSession.activeWalkKey
        val walkId = walkSession.walkId
        return notificationController.buildInitialFollowingForegroundNotification(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = walkId ?: "walk-${hikeId.orEmpty()}",
                title = walkSession.walkedHikeTitle,
                runState = when {
                    walkSession.isLocationOff -> LiveUpdateRunState.LOCATION_OFF
                    walkSession.phase == TrailWalkPhase.PAUSED -> LiveUpdateRunState.PAUSED
                    else -> LiveUpdateRunState.FOLLOWING
                },
                distanceMeters = walkProgress.metersLeft,
                isOnRoute = walkProgress.isOnRoute,
                progressPercent = (walkProgress.coveredFraction * PERCENT_SCALE).roundToInt(),
                remainingSeconds = walkProgress.secondsLeft,
                hikeId = hikeId,
                actionTarget = if (walkKey != null && walkId != null) {
                    LiveUpdateActionTarget.Walk(walkKey.hikeId, walkKey.startedAtEpochMillis, walkId)
                } else {
                    null
                }
            )
        )
    }

    /** An arrival noticed with the app closed: near the trail, following starts when the hiker sets off. */
    private fun nearTrailNotification(arriving: ArrivingTrail): Notification =
        notificationController.buildInitialFollowingForegroundNotification(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = "arrival-${arriving.hikeId.value}-${arriving.arrivalId}",
                title = arriving.title,
                runState = LiveUpdateRunState.NEAR_TRAIL,
                distanceMeters = 0.0,
                hikeId = arriving.hikeId.value,
                actionTarget = arriving.arrivalId.takeIf { it.isNotBlank() }?.let {
                    LiveUpdateActionTarget.Arrival(arriving.hikeId, it)
                }
            )
        )

    private fun toFallbackRunState(state: RecordingSessionState): LiveUpdateRunState? = when (state.phase) {
        RecordingPhase.WAITING_FOR_FIX -> LiveUpdateRunState.FINDING_GPS
        RecordingPhase.RECORDING -> LiveUpdateRunState.RECORDING
        RecordingPhase.PAUSED -> when {
            state.isLocationOff -> LiveUpdateRunState.LOCATION_OFF
            state.isAutoPaused -> LiveUpdateRunState.AUTO_PAUSED
            else -> LiveUpdateRunState.PAUSED
        }
        RecordingPhase.SAVING -> LiveUpdateRunState.SAVING
        RecordingPhase.IDLE,
        RecordingPhase.RECOVERING,
        RecordingPhase.FAILED -> null
    }

    private companion object {
        const val PERCENT_SCALE = 100.0
    }
}
