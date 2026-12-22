package app.openhikes.core.location

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.annotation.VisibleForTesting
import androidx.core.app.ServiceCompat
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Location [Service] keeping active GPS trail recording and background trail following alive
 * across background transitions while hosting the ongoing Android 16.0-safe Live Update notification.
 * It also runs, with an ordinary ongoing notification, while an arrival at the armed trail noticed
 * with the app closed waits for the hiker to set off, and goes when that gives up.
 *
 * Android can accept the start of this service and then refuse it the foreground, as it does the
 * `location` type to a service started in the background while location is allowed only while
 * using the app. The service then stops itself, and whoever asked for it hears so
 * ([RecordingServicePromotionGate]).
 */
@AndroidEntryPoint
class RecordingForegroundService : Service() {
    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var notificationController: LiveUpdateNotificationController

    @Inject
    lateinit var clock: HikeClock

    @Inject
    lateinit var titleWords: RecordingTitleWords

    @Inject
    lateinit var promotionGate: RecordingServicePromotionGate

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var serviceScope: CoroutineScope? = null
    private var stateObservationJob: Job? = null
    private var latestStartId: Int = 0
    private var isRunningForeground: Boolean = false
    private val actionsInFlight = AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val action = intent?.action
        when {
            NotificationActionDispatch.isTargetedAction(action) ->
                handleTargetedAction(action, startId, NotificationActionDispatch.readTarget(checkNotNull(intent)))
            action == ACTION_STOP_SERVICE -> stopForegroundService()
            else -> handleStart(startId, intent?.getStringExtra(EXTRA_START_REQUEST_ID))
        }
        return START_NOT_STICKY
    }

    private fun handleTargetedAction(action: String?, startId: Int, target: LiveUpdateActionTarget?) {
        val scope = serviceScope ?: return
        actionsInFlight.incrementAndGet()
        scope.launch {
            try {
                NotificationActionDispatch.perform(action, target, recordingController, trailWalkController)
                stopAfterAction(startId)
            } finally {
                actionsInFlight.decrementAndGet()
            }
        }
    }

    private fun isAnyActivityActive(): Boolean {
        val walkSession = trailWalkController.sessionState.value
        return recordingController.state.value.isActive ||
            walkSession.isWalkActive ||
            walkSession.isConfirmingArrival
    }

    /**
     * An instance a notification action started on its own (the notification outlived the service,
     * or the outing was restored without it) has nothing to keep it, whatever is under way: it stops
     * by the action's start ID, which never cancels a start queued since, such as the one an
     * engine asks for when the action resumes its outing. A foreground instance stops only once
     * nothing is under way and no newer start arrived.
     */
    private fun stopAfterAction(startId: Int) {
        if (!isRunningForeground) {
            stopSelf(startId)
        } else if (startId == latestStartId && !isAnyActivityActive()) {
            stopForegroundService()
        }
    }

    /** Whether a delivered notification action is still being carried out; tests wait on it. */
    @get:VisibleForTesting
    val hasActionsInFlight: Boolean
        get() = actionsInFlight.get() > 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stateObservationJob?.cancel()
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    private fun handleStart(startId: Int, requestId: String?) {
        val state = recordingController.state.value
        val walkSession = trailWalkController.sessionState.value
        val arriving = walkSession.arrivingTrail
        val notification = if (!state.isActive && !walkSession.isWalkActive && arriving != null) {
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
        val refusal = enterForeground(notification)
        when {
            refusal != null -> {
                promotionGate.refused(requestId, refusal)
                // By the refused start's ID, which never cancels one queued since: Android ends the
                // app when a service is stopped with a start still to be answered.
                stopSelf(startId)
            }
            promotionGate.promoted(requestId) -> stopForegroundService()
            else -> observeSessionCompletion()
        }
    }

    /**
     * Returns what Android refused the foreground with, or `null` once this service is in it: an
     * [IllegalStateException] for a start not allowed from the background or a type not allowed, a
     * [SecurityException] for a type whose permission is missing or not usable just now. An instance
     * already in the foreground stays there when Android refuses a later start, so that is none.
     */
    private fun enterForeground(notification: Notification): RuntimeException? = try {
        ServiceCompat.startForeground(
            this,
            RecordingNotificationBuilder.NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        )
        isRunningForeground = true
        null
    } catch (refused: IllegalStateException) {
        refused.takeUnless { isRunningForeground }
    } catch (refused: SecurityException) {
        refused.takeUnless { isRunningForeground }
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

    private fun observeSessionCompletion() {
        if (stateObservationJob?.isActive == true) return
        stateObservationJob = serviceScope?.launch {
            combine(
                recordingController.state,
                trailWalkController.sessionState
            ) { recState, walkState ->
                recState.isActive || walkState.isWalkActive || walkState.isConfirmingArrival
            }.collect { anyActive ->
                if (!anyActive) {
                    stopForegroundService()
                }
            }
        }
    }

    private fun stopForegroundService() {
        isRunningForeground = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(latestStartId)
    }

    companion object {
        private const val PERCENT_SCALE = 100.0
        const val ACTION_START = "app.openhikes.location.action.START_RECORDING"
        const val ACTION_PAUSE = "app.openhikes.location.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "app.openhikes.location.action.RESUME_RECORDING"
        const val ACTION_STOP_SERVICE = "app.openhikes.location.action.STOP_SERVICE"
        const val ACTION_DISMISS_ARRIVAL = "app.openhikes.location.action.DISMISS_ARRIVAL"

        /** Which request to [RecordingServicePromotionGate] a start answers. */
        const val EXTRA_START_REQUEST_ID = "app.openhikes.location.extra.START_REQUEST_ID"
        const val EXTRA_OPEN_RECORDING = "app.openhikes.location.extra.OPEN_RECORDING"
        const val EXTRA_OPEN_WALK_HIKE_ID = "app.openhikes.location.extra.OPEN_WALK_HIKE_ID"
        const val EXTRA_TARGET_KIND = "app.openhikes.location.extra.TARGET_KIND"
        const val EXTRA_RECORDING_SESSION_ID = "app.openhikes.location.extra.RECORDING_SESSION_ID"
        const val EXTRA_WALK_HIKE_ID = "app.openhikes.location.extra.WALK_HIKE_ID"
        const val EXTRA_WALK_STARTED_AT_EPOCH_MILLIS = "app.openhikes.location.extra.WALK_STARTED_AT_EPOCH_MILLIS"
        const val EXTRA_WALK_ID = "app.openhikes.location.extra.WALK_ID"
        const val EXTRA_ARRIVAL_HIKE_ID = "app.openhikes.location.extra.ARRIVAL_HIKE_ID"
        const val EXTRA_ARRIVAL_ID = "app.openhikes.location.extra.ARRIVAL_ID"
        internal const val TARGET_KIND_RECORDING = "recording"
        internal const val TARGET_KIND_WALK = "walk"
        internal const val TARGET_KIND_ARRIVAL = "arrival"
    }
}
