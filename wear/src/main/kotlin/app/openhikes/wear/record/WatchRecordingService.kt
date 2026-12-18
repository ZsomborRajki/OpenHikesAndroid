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
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The `location` foreground service that keeps a hike recorded on the watch going with the screen
 * off: fixes keep coming, and the process is not reclaimed mid-walk.
 *
 * Not exported; started only by [WatchRecorder] from the app on screen, and stopping itself once
 * nothing records. Its notification carries the walk's ongoing activity on the watch face: the
 * watch's own recording outranks the phone's and a followed trail's there, because the watch is
 * the only place to stop it. It is local to the watch, never bridged to the phone.
 */
@AndroidEntryPoint
class WatchRecordingService : Service() {
    @Inject
    lateinit var recorder: WatchRecorder

    @Inject
    lateinit var clock: OpenHikesClock

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var serviceScope: CoroutineScope? = null
    private var notificationJob: Job? = null
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    }

    /**
     * Every start enters the foreground before anything else, even when the walk already stopped:
     * a service started with `startForegroundService` that stops before `startForeground` takes
     * the app down. It then stops itself once nothing records, with the id of its latest start.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val active = recorder.state.value as? WatchRecordingState.Active
        if (!enterForeground(active)) {
            // Android refused (location permission taken back, or not started from the app on
            // screen). The walk stays recorded as far as it got; its journal is untouched.
            stopSelf(startId)
        } else if (active == null) {
            stopRecordingService()
        } else if (notificationJob?.isActive != true) {
            notificationJob = serviceScope?.launch { keepNotificationCurrent() }
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(active: WatchRecordingState.Active?): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            active?.let(::notification) ?: endingNotification(),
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
        recorder.state
            .map { it as? WatchRecordingState.Active }
            // Redrawn when its words or its clock's running change, not on every fix's metres.
            .distinctUntilChanged { old, new -> old?.let(::notificationKey) == new?.let(::notificationKey) }
            .collect { active ->
                if (active == null) {
                    stopRecordingService()
                } else if (ContextCompat.checkSelfPermission(
                        this@WatchRecordingService,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    NotificationManagerCompat.from(this@WatchRecordingService)
                        .notify(NOTIFICATION_ID, notification(active))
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

    private fun notificationKey(active: WatchRecordingState.Active): Any =
        listOf(active.walkId, active.isPaused, distance(active))

    private fun distance(active: WatchRecordingState.Active): String =
        WatchFigureFormatter.distance(resources, active.distanceMeters, active.distanceUnit)

    /** Shown for the moment a start that came after the walk stopped takes to stop again. */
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

    private fun notification(active: WatchRecordingState.Active): Notification {
        ensureChannel(this)
        val openRecording = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_RECORDING,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_RECORD, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = getString(if (active.isPaused) R.string.watch_paused_title else R.string.watch_recording_title)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hiking_24)
            .setContentTitle(title)
            .setContentText(distance(active))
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
    override fun start() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, WatchRecordingService::class.java))
        } catch (_: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: the app left the screen while Start
            // waited for the phone's answer.
        }
    }
}
