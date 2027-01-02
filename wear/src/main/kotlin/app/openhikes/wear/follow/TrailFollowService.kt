package app.openhikes.wear.follow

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
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingState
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
import kotlinx.coroutines.launch

/**
 * The `location` foreground service that keeps a trail followed with the screen off: fixes keep
 * coming and junctions are still tapped with the wrist down.
 *
 * Not exported; started only by [TrailFollowController] from the app on screen. Its notification
 * carries the follow's ongoing activity on the watch face, unless the phone or the watch is
 * recording: a recording outranks the follow there, so its own ongoing activity is the one shown.
 *
 * When Android ends the process under a follow (memory ran out, the app crashed, or location was taken
 * away), it starts the service again with no intent ([Service.START_STICKY]). Nothing of a follow is
 * stored, so it does not go on: a notification that may alert says that it stopped, and the hiker
 * follows the trail again from the app. Telling needs no foreground, which Android may refuse.
 */
@AndroidEntryPoint
class TrailFollowService : Service() {
    @Inject
    lateinit var controller: TrailFollowController

    @Inject
    lateinit var phone: PhoneRecordingRepository

    @Inject
    lateinit var recorder: WatchRecorder

    @Inject
    lateinit var units: WatchDistanceUnitSource

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var serviceScope: CoroutineScope? = null
    private var notificationJob: Job? = null
    private var lastStartId = 0

    internal var startForegroundAction: (Notification) -> Unit = { notification ->
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        )
    }

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    }

    /**
     * Every start from the app enters the foreground before anything else, even when the follow already ended:
     * a service started with `startForegroundService` that stops before `startForeground` takes
     * the app down. That is also why the app never stops it from outside.
     * Instead, it stops itself once the follow is over, with the id of
     * its latest start, so a follow started meanwhile keeps it.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val holdsFollow = if (intent == null) {
            // A follow started since then has a start of its own on the way, which stopSelf leaves be.
            if (controller.state.value == null) tellFollowStopped()
            stopSelf(startId)
            false
        } else {
            holdFollow(intent, startId)
        }
        return if (holdsFollow) START_STICKY else START_NOT_STICKY
    }

    /** `false` when there is no follow for a start from the app to hold, or Android refuses the foreground. */
    private fun holdFollow(intent: Intent, startId: Int): Boolean {
        val sessionId = intent.takeIf { it.hasExtra(EXTRA_SESSION_ID) }
            ?.getLongExtra(EXTRA_SESSION_ID, 0L)
        val state = controller.state.value?.takeUnless { it.reading.hasReachedEnd }
        if (!enterForeground(state)) {
            controller.onServiceRefused(sessionId)
            stopSelf(startId)
            return false
        }
        controller.onServicePromoted(sessionId)
        if (state == null) {
            stopFollowService()
        } else {
            NotificationManagerCompat.from(this).cancel(STOPPED_NOTIFICATION_ID)
            if (notificationJob?.isActive != true) {
                val scope = serviceScope ?: CoroutineScope(SupervisorJob() + mainDispatcher).also { serviceScope = it }
                notificationJob = scope.launch { keepNotificationCurrent() }
            }
        }
        return state != null
    }

    private fun tellFollowStopped() {
        val title = getString(R.string.follow_stopped_title)
        val text = getString(R.string.follow_stopped_body)
        // Its own channel, which may alert: the follow's is a quiet one, for what the hiker knows.
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(STOPPED_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(title)
                .build()
        )
        notifyIfAllowed(
            STOPPED_NOTIFICATION_ID,
            NotificationCompat.Builder(this, STOPPED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_hiking_24)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setLocalOnly(true)
                .setAutoCancel(true)
                .setContentIntent(openFollow())
                .build()
        )
    }

    private fun notifyIfAllowed(id: Int, notification: Notification) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            NotificationManagerCompat.from(this).notify(id, notification)
        }
    }

    /** Opens the trail being followed, or the home list with its trails when none is. */
    private fun openFollow(): PendingIntent = PendingIntent.getActivity(
        this,
        REQUEST_OPEN_FOLLOW,
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_FOLLOW, true),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** `false` when Android refuses, such as when location permission was taken back meanwhile. */
    private fun enterForeground(state: TrailFollowState?): Boolean = try {
        startForegroundAction(
            state?.let {
                val recordingOutranks = phone.state.value.display is WatchPhoneRecordingDisplay.Active ||
                    recorder.state.value is WatchRecordingState.Active
                notification(Shown(it, recordingOutranks, units.current()))
            } ?: endingNotification()
        )
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException: started while the app was not in front.
        false
    }

    private fun stopFollowService() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private suspend fun keepNotificationCurrent() {
        combine(controller.state, phone.state, recorder.state, units.unit) { follow, phoneLink, watch, _ ->
            follow?.let {
                val recordingOutranks =
                    phoneLink.display is WatchPhoneRecordingDisplay.Active || watch is WatchRecordingState.Active
                Shown(it, recordingOutranks, units.current())
            }
        }
            .distinctUntilChanged { old, new -> old?.let { notificationKey(it) } == new?.let { notificationKey(it) } }
            .collect { current ->
                if (current == null || current.follow.reading.hasReachedEnd) {
                    stopFollowService()
                } else {
                    notifyIfAllowed(NOTIFICATION_ID, notification(current))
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

    /** Redrawn only when its words change, not on every fix. */
    private fun notificationKey(shown: Shown): Any =
        listOf(shown.follow.title, distanceLeft(shown), shown.follow.reading.isOnTrail, shown.recordingOutranks)

    private fun distanceLeft(shown: Shown): String = getString(
        R.string.follow_left,
        WatchFigureFormatter.distance(resources, shown.follow.reading.metersLeft, shown.distanceUnit)
    )

    /** Shown for the moment a start that came after the follow ended takes to stop again. */
    private fun endingNotification(): Notification {
        ensureChannel(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hiking_24)
            .setContentTitle(getString(R.string.follow_channel_name))
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setSilent(true)
            .setLocalOnly(true)
            .build()
    }

    private fun notification(shown: Shown): Notification {
        ensureChannel(this)
        val openFollow = openFollow()
        val title = getString(R.string.follow_notification_title, shown.follow.title)
        val text = distanceLeft(shown)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hiking_24)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openFollow)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (!shown.recordingOutranks) {
            OngoingActivity.Builder(this, NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_hiking_24)
                .setTouchIntent(openFollow)
                .setTitle(title)
                .setStatus(Status.forPart(Status.TextPart(text)))
                .build()
                .apply(this)
        }
        return builder.build()
    }

    /** What the notification is drawn from. */
    private data class Shown(
        val follow: TrailFollowState,
        val recordingOutranks: Boolean,
        val distanceUnit: DistanceUnit
    )

    companion object {
        const val CHANNEL_ID = "trail_following"
        const val NOTIFICATION_ID = 9302
        const val STOPPED_CHANNEL_ID = "trail_following_stopped"
        const val STOPPED_NOTIFICATION_ID = 9305
        const val EXTRA_SESSION_ID = "app.openhikes.wear.FOLLOW_SESSION_ID"
        private const val REQUEST_OPEN_FOLLOW = 1

        fun ensureChannel(context: Context) {
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.follow_channel_name))
                    .setDescription(context.getString(R.string.follow_channel_description))
                    .setShowBadge(false)
                    .build()
            )
        }
    }
}

/**
 * Starts [TrailFollowService]. It is never stopped from outside: stopping it before it has entered
 * the foreground would take the app down, so it stops itself once [TrailFollowController.state]
 * says the follow is over.
 */
class SystemFollowServiceStarter @Inject constructor(@ApplicationContext private val context: Context) :
    FollowServiceStarter {
    override fun start(sessionId: Long): Boolean = try {
        ContextCompat.startForegroundService(
            context,
            Intent(context, TrailFollowService::class.java).putExtra(TrailFollowService.EXTRA_SESSION_ID, sessionId)
        )
        true
    } catch (_: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException: the app was not in front.
        false
    } catch (_: SecurityException) {
        false
    }
}
