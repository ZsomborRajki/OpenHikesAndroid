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
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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
 * carries the follow's ongoing activity on the watch face, unless the phone is recording: a phone
 * recording outranks the follow there, so its own ongoing activity is the one shown.
 */
@AndroidEntryPoint
class TrailFollowService : Service() {
    @Inject
    lateinit var controller: TrailFollowController

    @Inject
    lateinit var phone: PhoneRecordingRepository

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private var serviceScope: CoroutineScope? = null

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = controller.state.value
        if (state != null && enterForeground(state)) {
            serviceScope?.launch { keepNotificationCurrent() }
        } else {
            if (state != null) controller.stop()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** `false` when Android refuses, such as when location permission was taken back meanwhile. */
    private fun enterForeground(state: TrailFollowState): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(state, phoneRecords = false),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        )
        true
    } catch (_: SecurityException) {
        false
    }

    private suspend fun keepNotificationCurrent() {
        combine(controller.state, phone.state) { follow, phoneLink ->
            follow?.let { it to (phoneLink.display is WatchPhoneRecordingDisplay.Active) }
        }
            .distinctUntilChanged { old, new -> old?.let { notificationKey(it) } == new?.let { notificationKey(it) } }
            .collect { current ->
                if (current == null || current.first.reading.hasReachedEnd) {
                    stopSelf()
                } else if (ContextCompat.checkSelfPermission(
                        this@TrailFollowService,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    NotificationManagerCompat.from(this@TrailFollowService)
                        .notify(NOTIFICATION_ID, notification(current.first, current.second))
                }
            }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    /** Redrawn only when its words change, not on every fix. */
    private fun notificationKey(current: Pair<TrailFollowState, Boolean>): Any {
        val (state, phoneRecords) = current
        return listOf(state.title, distanceLeft(state), state.reading.isOnTrail, phoneRecords)
    }

    private fun distanceLeft(state: TrailFollowState): String = getString(
        R.string.follow_left,
        WatchFigureFormatter.distance(resources, state.reading.metersLeft, state.distanceUnit)
    )

    private fun notification(state: TrailFollowState, phoneRecords: Boolean): Notification {
        ensureChannel(this)
        val openFollow = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_FOLLOW,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_FOLLOW, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = getString(R.string.follow_notification_title, state.title)
        val text = distanceLeft(state)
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
        if (!phoneRecords) {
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

    companion object {
        const val CHANNEL_ID = "trail_following"
        const val NOTIFICATION_ID = 9302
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

/** Starts and stops [TrailFollowService]. */
class SystemFollowServiceStarter @Inject constructor(@ApplicationContext private val context: Context) :
    FollowServiceStarter {
    override fun start() {
        ContextCompat.startForegroundService(context, Intent(context, TrailFollowService::class.java))
    }

    override fun stop() {
        context.stopService(Intent(context, TrailFollowService::class.java))
    }
}
