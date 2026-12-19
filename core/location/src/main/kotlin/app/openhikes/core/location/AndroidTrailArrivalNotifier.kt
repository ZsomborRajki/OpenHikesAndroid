package app.openhikes.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.ArmedTrail
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Posts "You're at the trail" on the Hike Reminders channel when an arrival could not start the
 * walk itself, because Android refused the foreground service. Tapping it opens the trail, whose
 * screen then starts following as soon as the hiker walks along it, the way it does in the app.
 */
internal class AndroidTrailArrivalNotifier @Inject constructor(@ApplicationContext private val context: Context) :
    TrailArrivalNotifier {
    @SuppressLint("MissingPermission")
    override fun notifyArrival(armed: ArmedTrail) {
        val manager = NotificationManagerCompat.from(context)
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED &&
            manager.areNotificationsEnabled()
        if (!allowed) return
        context.getSystemService(NotificationManager::class.java)?.let { system ->
            reminderChannels(context).forEach(system::createNotificationChannel)
        }
        val launch = (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
            .setPackage(context.packageName)
            .putExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID, armed.hikeId.value)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, AndroidHikeReminderNotifier.CHANNEL_ACTIVITY_ID)
            .setSmallIcon(OpenHikesIcons.Hiking)
            .setContentTitle(context.getString(R.string.trail_arrival_title, armed.title))
            .setContentText(context.getString(R.string.trail_arrival_body))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val NOTIFICATION_ID = 5102
        const val REQUEST_CODE_OPEN = 5103
    }
}
