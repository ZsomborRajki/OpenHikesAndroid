package app.openhikes.core.location

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.annotation.VisibleForTesting
import androidx.core.app.ServiceCompat
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.model.LiveUpdateActionTarget
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
 *
 * ## When Android ends the process
 *
 * A hike must not end unnoticed because memory ran out, the app crashed, or a permission was taken
 * away. While it is in the foreground the service is [Service.START_STICKY]: Android starts it again
 * within seconds, later under memory pressure, with no intent. It then **carries the hike on**, the
 * way opening the app does and by the same rules ([RecordingController.recoverOpenSession],
 * [TrailWalkController.restoreAtLaunch]): a recording that was running and was written to in the last
 * five minutes, or a followed trail. The ongoing notification is back with it, so nothing is
 * recorded that the hiker did not start and cannot see, and the unrecorded gap is a break in the
 * track, never distance.
 *
 * What cannot go on by itself is **told, never dropped**: [InterruptedHikeNotice] posts that the hike
 * stopped and why, the service stops, and the hike waits on disk for the hiker to open the app. That
 * is a hike whose location permission is gone (taking it away ends the process), a recording that
 * had paused by itself or had written nothing for longer, and any restart Android refuses the
 * foreground. What the hiker had paused lost nothing, so nothing is said of it.
 *
 * What the hiker had paused must not go on by itself either, and only the disk can tell the next
 * process that they did. While a phone that takes no write at all keeps their pause off it
 * ([CutOffHikeCheck.wouldMissHikersPause]), the service is [Service.START_NOT_STICKY], and sticky
 * again as soon as the pause is written or over.
 *
 * A process that keeps ending is not kept alive for ever: Android waits longer before each restart
 * of a service that did not run for a minute, and gives it up when it keeps crashing; a recording goes on
 * only within those five minutes of its last write, and a walk only until it counts as abandoned.
 *
 * Android allows the restart in the background with location allowed only while using the app: it
 * keeps the service's record, and with it the leave the service got when it was started from the
 * app's screen, until the service leaves the foreground or is stopped (`ActiveServices`
 * `resetFgsRestrictionLocked`, the same in the sources of Android 15 to 17). That is how it behaves,
 * not something the documentation promises, so a refusal is always expected. One is known: a process
 * that ends just as the app leaves the screen, when Android takes the service of an app it no longer
 * finds running out of the foreground (`updateForegroundApps`), and the leave with it.
 *
 * Android does not start the service again:
 * - after a restart of the phone or an update of the app, which [InterruptedHikeCheckReceiver] tells
 *   the hiker of;
 * - when the hiker stopped the app themselves, by *Force stop* or *Stop* in the list of active apps:
 *   nothing of it may run then, and the hike is brought back when they open it;
 * - when the app keeps crashing, or a phone maker's battery saver forbids it. The next restart of the
 *   phone, update, or launch is then the next chance to tell.
 */
@AndroidEntryPoint
class RecordingForegroundService : Service() {
    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var startNotification: ServiceStartNotification

    @Inject
    lateinit var promotionGate: RecordingServicePromotionGate

    @Inject
    lateinit var cutOffHikes: CutOffHikeCheck

    @Inject
    lateinit var interruptedHikeNotice: InterruptedHikeNotice

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var serviceScope: CoroutineScope? = null
    private var stateObservationJob: Job? = null
    private var latestStartId: Int = 0
    private var isRunningForeground: Boolean = false

    /** Whether the last answer to Android asked for a restart. */
    private var isSticky: Boolean = false
    private val isWorthRestarting: Boolean
        get() = isRunningForeground && !cutOffHikes.wouldMissHikersPause.value
    private val actionsInFlight = AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        serviceScope?.launch { cutOffHikes.wouldMissHikersPause.collect { answerAgainIfChanged() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val action = intent?.action
        when {
            intent == null -> carryOnAfterRestart(startId)
            NotificationActionDispatch.isTargetedAction(action) ->
                handleTargetedAction(action, startId, NotificationActionDispatch.readTarget(intent))
            action == ACTION_STOP_SERVICE -> stopForegroundService()
            action == ACTION_ANSWER_AGAIN -> if (!isRunningForeground) stopSelf(startId)
            else -> handleStart(startId, intent.getStringExtra(EXTRA_START_REQUEST_ID))
        }
        // The latest answer counts for the whole service, so a notification action must not take back
        // what the start before it asked for, nor a restart that is still looking at what it left.
        isSticky = intent == null || isWorthRestarting
        return if (isSticky) START_STICKY else START_NOT_STICKY
    }

    /** Android asks whether to restart the service only at a start, so a new answer takes another one. */
    private fun answerAgainIfChanged() {
        if (!isRunningForeground || isSticky == isWorthRestarting) return
        try {
            startService(Intent(this, RecordingForegroundService::class.java).setAction(ACTION_ANSWER_AGAIN))
        } catch (_: IllegalStateException) {
            // Refused, as an app in the background can be: the last answer stands.
        }
    }

    private fun handleTargetedAction(action: String?, startId: Int, target: LiveUpdateActionTarget?) = launchAction {
        NotificationActionDispatch.perform(action, target, recordingController, trailWalkController)
        stopAfterAction(startId)
    }

    private fun launchAction(action: suspend () -> Unit) {
        val scope = serviceScope ?: return
        actionsInFlight.incrementAndGet()
        scope.launch {
            try {
                action()
            } finally {
                actionsInFlight.decrementAndGet()
            }
        }
    }

    /**
     * Android started the service again after ending its process. It enters the foreground before the
     * hike is brought back, so that the start the engines then ask for comes from an app that has a
     * foreground service. The app may have been opened meanwhile and be doing the same: each brings a
     * hike back only once, and whatever is going on by then keeps the service.
     *
     * To its end though the service is gone: an engine that Android gives no location stops it, and
     * the hiker is still to be told.
     */
    private fun carryOnAfterRestart(startId: Int) = launchAction {
        withContext(NonCancellable) {
            val cutOff = cutOffHikes.find()
            val mayEnter = cutOff?.canGoOn == true && !isRunningForeground
            val entered = mayEnter && enterForeground(startNotification.build()) == null
            if (entered) {
                recordingController.recoverOpenSession()
                trailWalkController.restoreAtLaunch()
            }
            if (isAnyActivityGoingOn()) {
                if (isRunningForeground) observeSessionCompletion()
            } else {
                cutOff?.let { interruptedHikeNotice.tellCutOff(it.hike) }
                if (entered) stopForegroundService()
            }
            if (!isRunningForeground) stopSelf(startId)
        }
    }

    /** Running, or waiting only for Location to come back on; not waiting for the hiker. */
    private fun isAnyActivityGoingOn(): Boolean {
        val recording = recordingController.state.value
        return (recording.isActive && recording.controlPhase.isCapturingFixes) ||
            trailWalkController.sessionState.value.isGoingOn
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
        val refusal = enterForeground(startNotification.build())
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
        const val ACTION_START = "app.openhikes.location.action.START_RECORDING"
        const val ACTION_PAUSE = "app.openhikes.location.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "app.openhikes.location.action.RESUME_RECORDING"
        const val ACTION_STOP_SERVICE = "app.openhikes.location.action.STOP_SERVICE"
        private const val ACTION_ANSWER_AGAIN = "app.openhikes.location.action.ANSWER_AGAIN"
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
