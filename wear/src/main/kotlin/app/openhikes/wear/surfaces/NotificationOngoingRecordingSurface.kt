package app.openhikes.wear.surfaces

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.ui.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shows the phone's hike as a Wear OS ongoing activity: an ongoing notification whose stopwatch
 * the system runs from the reading's anchor, so a quiet walk costs no updates.
 *
 * A plain ongoing notification rather than a foreground service's: the watch records nothing of the
 * phone's hike and holds no sensor for it, so there is nothing to keep alive. The notification is
 * local to the watch (it is never bridged back to the phone that already shows its own Live Update)
 * and times out with the reading, so a phone that stopped talking never leaves a stopwatch on the
 * wrist.
 */
@Singleton
class NotificationOngoingRecordingSurface @Inject constructor(@ApplicationContext private val context: Context) :
    OngoingRecordingSurface {
    private val notifications = NotificationManagerCompat.from(context)

    override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel()
        val title = context.getString(
            if (active.isPaused) R.string.ongoing_paused_title else R.string.ongoing_recording_title
        )
        val distance = WatchFigureFormatter.distance(
            context.resources,
            active.recording.distanceMeters,
            distanceUnit
        )
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PHONE, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hiking_24)
            .setContentTitle(title)
            .setContentText(distance)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openApp)
            .setTimeoutAfter(HeldPhoneRecording.EXPIRY_MILLIS)
        OngoingActivity.Builder(context, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_hiking_24)
            .setTouchIntent(openApp)
            .setTitle(title)
            .setStatus(Status.forPart(stopwatch(active.held)))
            .build()
            .apply(context)
        notifications.notify(NOTIFICATION_ID, builder.build())
    }

    override fun hide() {
        notifications.cancel(NOTIFICATION_ID)
    }

    /** Runs from the anchor while recording; frozen at the reading while paused. */
    private fun stopwatch(held: HeldPhoneRecording): Status.StopwatchPart {
        val anchor = held.receivedAtMonotonicMillis - (held.recording.elapsedSeconds * MILLIS_PER_SECOND).toLong()
        return if (held.clockAnchorMonotonicMillis != null) {
            Status.StopwatchPart(anchor)
        } else {
            Status.StopwatchPart(anchor, held.receivedAtMonotonicMillis)
        }
    }

    private fun ensureChannel() {
        notifications.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.ongoing_channel_name))
                .setDescription(context.getString(R.string.ongoing_channel_description))
                .setShowBadge(false)
                .build()
        )
    }

    companion object {
        const val CHANNEL_ID = "phone_recording"
        const val NOTIFICATION_ID = 9301
        private const val MILLIS_PER_SECOND = 1000.0
    }
}
