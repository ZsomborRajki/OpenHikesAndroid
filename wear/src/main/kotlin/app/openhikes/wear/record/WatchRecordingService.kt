package app.openhikes.wear.record

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.surfaces.WatchSurfacesSync
import app.openhikes.wear.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The `location` foreground service that keeps a hike recorded on the watch going with the screen
 * off: fixes keep coming, and the process is among the last that Android reclaims.
 *
 * Not exported; started only by [WatchRecorder] on a tap in the app on screen (Start and Continue
 * start it before they wait to hear from the phone, and Resume again), or by Android after it ended
 * the process, and stopping itself once nothing records or waits to ([needsService]). A tap's start
 * tells the recorder whether it entered the foreground ([WatchRecorder.onServiceRunning]) or could
 * not ([WatchRecorder.onServiceRefused]), so that it never leaves a walk shown recording without
 * it, nor confirms one on the wrist before. Its notification carries the walk's ongoing activity on
 * the watch face: the watch's own recording outranks the phone's and a followed trail's there,
 * because the watch is the only place to stop it.
 * It is local to the watch, never bridged to the phone.
 *
 * ## When Android ends the process
 *
 * As on the phone, a hike must not end unnoticed because memory ran out, the app crashed, or location
 * was taken away. While it holds a walk in the foreground the service is [Service.START_STICKY]:
 * Android starts it again within seconds, later under memory pressure or when the process ends over and
 * over (over a minute by the fourth time), with no intent, and it has the
 * walk carried on or told of ([WatchRecorder.carryOnAfterRestart]). Nothing makes such a restart enter
 * the foreground in time, so it does so only for a walk that goes on.
 *
 * Android's documentation promises no foreground to a `location` service started in the background,
 * and names no exception for watches. Its sources give a service started again the leave it got from
 * the app on screen; what is known of that is in the KDoc of the phone's `RecordingForegroundService`.
 * So a refusal is always expected, and the walk then waits for the hiker. After a restart of the watch
 * or an update of the app no service is started again:
 * [app.openhikes.wear.surfaces.InterruptedHikeCheckReceiver] has the hiker told.
 */
@AndroidEntryPoint
class WatchRecordingService : Service() {
    @Inject
    lateinit var recorder: WatchRecorder

    @Inject
    lateinit var units: WatchDistanceUnitSource

    @Inject
    lateinit var clock: HikeClock

    @Inject
    lateinit var surfacesSync: WatchSurfacesSync

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var serviceScope: CoroutineScope? = null
    private val scope: CoroutineScope
        get() = serviceScope ?: CoroutineScope(SupervisorJob() + mainDispatcher).also { serviceScope = it }
    private var notificationJob: Job? = null
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    }

    /**
     * Every start from the app enters the foreground before anything else, even when the walk already
     * stopped: a service started with `startForegroundService` that stops before `startForeground`
     * takes the app down. It then stops itself once nothing records, with the id of its latest start.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val asksForRestart = if (intent == null) {
            carryOnAfterRestart()
            true
        } else {
            holdWalk(startId)
        }
        return if (asksForRestart) START_STICKY else START_NOT_STICKY
    }

    /** `false` when there is no walk for a start from the app to hold, or Android refuses the foreground. */
    private fun holdWalk(startId: Int): Boolean {
        val current = recorder.state.value
        val holdsWalk = current.needsService
        if (!enterForeground(current as? WatchRecordingState.Active)) {
            // Android refused (location permission taken back, or not started from the app on
            // screen). The recorder pauses a walk recording, and says why; its journal is kept.
            recorder.onServiceRefused()
            stopSelf(startId)
            return false
        }
        if (holdsWalk) {
            recorder.onServiceRunning()
            startNotificationJob()
        } else {
            stopRecordingService()
        }
        return holdsWalk
    }

    /**
     * Has the walk of the process that ended go on here, or the notification of an interrupted hike say
     * that it does not, before the service and what keeps the process with it go. A Start or Continue
     * tapped meanwhile brings a start of its own, which keeps the service.
     */
    private fun carryOnAfterRestart() {
        scope.launch {
            var isInForeground = false
            recorder.carryOnAfterRestart {
                withContext(mainDispatcher) { enterForeground(active = null).also { isInForeground = it } }
            }.join()
            if (recorder.state.value.needsService) {
                if (isInForeground) startNotificationJob()
            } else {
                surfacesSync.awaitJournalShown()
                if (!recorder.state.value.needsService) stopRecordingService()
            }
        }
    }

    private fun startNotificationJob() {
        if (notificationJob?.isActive != true) notificationJob = scope.launch { keepNotificationCurrent() }
    }

    private fun enterForeground(active: WatchRecordingState.Active?): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            active?.let { notification(it, units.current()) } ?: endingNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        )
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException: started while the app was not in front.
        false
    }

    private fun stopRecordingService() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private suspend fun keepNotificationCurrent() {
        combine(recorder.state, units.unit) { state, _ -> state to units.current() }
            .takeWhile { (state, _) -> state.needsService }
            .map { (state, unit) -> (state as? WatchRecordingState.Active)?.let { it to unit } }
            // Redrawn when its words or its clock's running change, not on every fix's metres.
            .distinctUntilChanged { old, new -> old?.let(::notificationKey) == new?.let(::notificationKey) }
            .onCompletion { cause -> if (cause == null) stopRecordingService() }
            .collect { shown ->
                // A Start still waiting to hear from the phone keeps the starting notification.
                val canNotify = ContextCompat.checkSelfPermission(
                    this@WatchRecordingService,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (shown != null && canNotify) {
                    val (active, unit) = shown
                    NotificationManagerCompat.from(this@WatchRecordingService)
                        .notify(NOTIFICATION_ID, notification(active, unit))
                }
            }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        notificationJob = null
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    private fun notificationKey(shown: Pair<WatchRecordingState.Active, DistanceUnit>): Any {
        val (active, unit) = shown
        return listOf(active.walkId, active.isPaused, active.isAutoPaused, distance(active, unit))
    }

    private fun distance(active: WatchRecordingState.Active, unit: DistanceUnit): String =
        WatchFigureFormatter.distance(resources, active.distanceMeters, unit)

    /** Shown while a Start or a restart waits to hear from the phone, or the moment a late start takes to stop. */
    private fun endingNotification(): Notification {
        ensureChannel(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hiking_24)
            .setContentTitle(getString(R.string.watch_channel_name))
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setSilent(true)
            .setLocalOnly(true)
            .build()
    }

    private fun notification(active: WatchRecordingState.Active, unit: DistanceUnit): Notification {
        ensureChannel(this)
        val openRecording = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_RECORDING,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_RECORD, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = getString(active.title)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hiking_24)
            .setContentTitle(title)
            .setContentText(distance(active, unit))
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openRecording)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        OngoingActivity.Builder(this, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_hiking_24)
            .setTouchIntent(openRecording)
            .setTitle(title)
            .setStatus(Status.forPart(stopwatch(active.clock)))
            .build()
            .apply(this)
        return builder.build()
    }

    /** The walk's clock in the stopwatch's own time base: running, or stood still while paused. */
    private fun stopwatch(walkClock: WatchWalkClock): Status.StopwatchPart {
        val nowMonotonic = clock.monotonicMillis()
        val active = walkClock.activeMillisAt(clock.nowEpochMillis())
        val anchor = nowMonotonic - active
        return if (walkClock.isRunning) Status.StopwatchPart(anchor) else Status.StopwatchPart(anchor, nowMonotonic)
    }

    companion object {
        const val CHANNEL_ID = "watch_recording"
        const val NOTIFICATION_ID = 9303
        private const val REQUEST_OPEN_RECORDING = 2

        fun ensureChannel(context: Context) {
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.watch_channel_name))
                    .setDescription(context.getString(R.string.watch_channel_description))
                    .setShowBadge(false)
                    .build()
            )
        }
    }
}

/**
 * Starts [WatchRecordingService]. It is never stopped from outside: it stops itself once
 * [WatchRecorder.state] says nothing records.
 */
class SystemRecordingServiceStarter @Inject constructor(@ApplicationContext private val context: Context) :
    RecordingServiceStarter {
    override fun start(): Boolean = try {
        ContextCompat.startForegroundService(context, Intent(context, WatchRecordingService::class.java))
        true
    } catch (_: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException: the app was not in front.
        false
    } catch (_: SecurityException) {
        false
    }
}
