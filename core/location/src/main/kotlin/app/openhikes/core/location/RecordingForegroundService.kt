package app.openhikes.core.location

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import dagger.hilt.android.AndroidEntryPoint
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
    lateinit var clock: OpenHikesClock

    @Inject
    lateinit var titleWords: RecordingTitleWords

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var serviceScope: CoroutineScope? = null
    private var stateObservationJob: Job? = null
    private var latestStartId: Int = 0
    private var isRunningForeground: Boolean = false

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_PAUSE -> handleTargetedAction(startId, intent.readActionTarget()) { target ->
                when (target) {
                    is LiveUpdateActionTarget.Recording ->
                        recordingController.pause(expectedSessionId = target.sessionId)
                    is LiveUpdateActionTarget.Walk -> trailWalkController.pause(target.walkKey)
                    is LiveUpdateActionTarget.Arrival,
                    null -> Unit
                }
            }
            ACTION_RESUME -> handleTargetedAction(startId, intent.readActionTarget()) { target ->
                when (target) {
                    is LiveUpdateActionTarget.Recording ->
                        recordingController.resume(expectedSessionId = target.sessionId)
                    is LiveUpdateActionTarget.Walk -> trailWalkController.resume(target.walkKey)
                    is LiveUpdateActionTarget.Arrival,
                    null -> Unit
                }
            }
            ACTION_DISMISS_ARRIVAL -> handleTargetedAction(startId, intent.readActionTarget()) { target ->
                if (target is LiveUpdateActionTarget.Arrival) {
                    trailWalkController.dismissArrival(
                        expectedHikeId = target.hikeId,
                        expectedArrivalId = target.arrivalId
                    )
                }
            }
            ACTION_STOP_SERVICE -> stopForegroundService()
            else -> handleStart()
        }
        return START_NOT_STICKY
    }

    private fun handleTargetedAction(
        startId: Int,
        target: LiveUpdateActionTarget?,
        execute: suspend (LiveUpdateActionTarget?) -> Unit
    ) {
        serviceScope?.launch {
            execute(target)
            stopIfIdle(startId)
        }
    }

    private fun isAnyActivityActive(): Boolean {
        val walkSession = trailWalkController.sessionState.value
        return recordingController.state.value.isActive ||
            walkSession.isWalkActive ||
            walkSession.isConfirmingArrival
    }

    private fun stopIfIdle(startId: Int) {
        if (startId != latestStartId || isAnyActivityActive()) return
        if (isRunningForeground) {
            stopForegroundService()
        } else {
            stopSelf(startId)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stateObservationJob?.cancel()
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    private fun handleStart() {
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
                        timerStartEpochMillis = state.sessionStartedAtEpochMillis,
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
        isRunningForeground = true
        ServiceCompat.startForeground(
            this,
            RecordingNotificationBuilder.NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        )
        observeSessionCompletion()
    }

    private fun followingNotification(walkSession: TrailWalkSessionState): Notification {
        val walkProgress = trailWalkController.progressState.value
        val hikeId = walkSession.walkedHikeId?.value
        val walkKey = walkSession.activeWalkKey
        return notificationController.buildInitialFollowingForegroundNotification(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = walkKey?.let { "walk-${it.hikeId.value}-${it.startedAtEpochMillis}" }
                    ?: "walk-${hikeId.orEmpty()}",
                title = walkSession.walkedHikeTitle,
                runState = if (walkSession.phase == TrailWalkPhase.PAUSED) {
                    LiveUpdateRunState.PAUSED
                } else {
                    LiveUpdateRunState.FOLLOWING
                },
                distanceMeters = walkProgress.metersLeft,
                isOnRoute = walkProgress.isOnRoute,
                progressPercent = (walkProgress.coveredFraction * PERCENT_SCALE).roundToInt(),
                remainingSeconds = walkProgress.secondsLeft,
                hikeId = hikeId,
                actionTarget = walkKey?.let { LiveUpdateActionTarget.Walk(it.hikeId, it.startedAtEpochMillis) }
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
        RecordingPhase.PAUSED -> if (state.isAutoPaused) LiveUpdateRunState.AUTO_PAUSED else LiveUpdateRunState.PAUSED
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
        stopSelf()
    }

    private fun Intent.readActionTarget(): LiveUpdateActionTarget? = when (getStringExtra(EXTRA_TARGET_KIND)) {
        TARGET_KIND_RECORDING -> getStringExtra(EXTRA_RECORDING_SESSION_ID)
            ?.takeIf { it.isNotBlank() }
            ?.let(LiveUpdateActionTarget::Recording)
        TARGET_KIND_WALK -> {
            val hikeId = getStringExtra(EXTRA_WALK_HIKE_ID)?.takeIf { it.isNotBlank() }
            if (hikeId != null && hasExtra(EXTRA_WALK_STARTED_AT_EPOCH_MILLIS)) {
                LiveUpdateActionTarget.Walk(
                    hikeId = HikeId(hikeId),
                    startedAtEpochMillis = getLongExtra(EXTRA_WALK_STARTED_AT_EPOCH_MILLIS, 0L)
                )
            } else {
                null
            }
        }
        TARGET_KIND_ARRIVAL -> {
            val hikeId = getStringExtra(EXTRA_ARRIVAL_HIKE_ID)?.takeIf { it.isNotBlank() }
            val arrivalId = getStringExtra(EXTRA_ARRIVAL_ID)?.takeIf { it.isNotBlank() }
            if (hikeId != null && arrivalId != null) {
                LiveUpdateActionTarget.Arrival(HikeId(hikeId), arrivalId)
            } else {
                null
            }
        }
        else -> null
    }

    companion object {
        private const val PERCENT_SCALE = 100.0
        const val ACTION_START = "app.openhikes.location.action.START_RECORDING"
        const val ACTION_PAUSE = "app.openhikes.location.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "app.openhikes.location.action.RESUME_RECORDING"
        const val ACTION_STOP_SERVICE = "app.openhikes.location.action.STOP_SERVICE"
        const val ACTION_DISMISS_ARRIVAL = "app.openhikes.location.action.DISMISS_ARRIVAL"
        const val EXTRA_OPEN_RECORDING = "app.openhikes.location.extra.OPEN_RECORDING"
        const val EXTRA_OPEN_WALK_HIKE_ID = "app.openhikes.location.extra.OPEN_WALK_HIKE_ID"
        const val EXTRA_TARGET_KIND = "app.openhikes.location.extra.TARGET_KIND"
        const val EXTRA_RECORDING_SESSION_ID = "app.openhikes.location.extra.RECORDING_SESSION_ID"
        const val EXTRA_WALK_HIKE_ID = "app.openhikes.location.extra.WALK_HIKE_ID"
        const val EXTRA_WALK_STARTED_AT_EPOCH_MILLIS = "app.openhikes.location.extra.WALK_STARTED_AT_EPOCH_MILLIS"
        const val EXTRA_ARRIVAL_HIKE_ID = "app.openhikes.location.extra.ARRIVAL_HIKE_ID"
        const val EXTRA_ARRIVAL_ID = "app.openhikes.location.extra.ARRIVAL_ID"
        internal const val TARGET_KIND_RECORDING = "recording"
        internal const val TARGET_KIND_WALK = "walk"
        internal const val TARGET_KIND_ARRIVAL = "arrival"
    }
}
