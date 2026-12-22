package app.openhikes.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R as CoreUiR
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Posts an interrupted hike on a channel of its own, which may alert: the recording's is a quiet one
 * for what the hiker knows, and *Hike Reminders* can be turned off by a hiker who still wants to
 * hear that a recording stopped. It only shows and opens; what to do about the hike is asked on the
 * screen a tap opens. A paired watch gets it too, as it gets any notification of the phone's.
 */
internal class AndroidInterruptedHikeNotifier @Inject constructor(@ApplicationContext private val context: Context) :
    InterruptedHikeNotifier {
    private val notifications = NotificationManagerCompat.from(context)

    @SuppressLint("MissingPermission")
    override fun tell(hike: InterruptedHike) {
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!allowed) return
        context.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(interruptedHikeChannel(context))
        val walkedHikeId = hike.walkedHikeId
        val title = when {
            walkedHikeId != null -> R.string.interrupted_walk_title
            hike.why == HikeInterruption.NOT_STARTED -> CoreUiR.string.activity_walk_start_refused_title
            hike.why == HikeInterruption.NOT_TAKEN_OVER -> CoreUiR.string.activity_walk_resume_refused_title
            else -> R.string.interrupted_recording_title
        }
        val body = context.getString(hike.why.body)
        val launch = (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (walkedHikeId == null) {
            launch.putExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING, true)
        } else {
            launch.putExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID, walkedHikeId.value)
        }
        val id = if (walkedHikeId == null) RECORDING_NOTIFICATION_ID else WALK_NOTIFICATION_ID
        val open = PendingIntent.getActivity(
            context,
            id,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        notifications.notify(
            id,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(OpenHikesIcons.Hiking)
                .setContentTitle(context.getString(title))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
        )
    }

    override fun withdrawRecording() = notifications.cancel(RECORDING_NOTIFICATION_ID)

    override fun withdrawWalk() = notifications.cancel(WALK_NOTIFICATION_ID)

    @get:StringRes
    private val HikeInterruption.body: Int
        get() = when (this) {
            HikeInterruption.STORAGE_FULL -> R.string.interrupted_hike_storage_full
            HikeInterruption.NOT_WRITTEN -> R.string.interrupted_hike_not_written
            HikeInterruption.LOCATION_NOT_ALLOWED -> R.string.interrupted_hike_location_not_allowed
            HikeInterruption.NO_LOCATION -> R.string.interrupted_hike_no_location
            HikeInterruption.NOT_STARTED -> CoreUiR.string.activity_walk_start_refused_body
            HikeInterruption.NOT_TAKEN_OVER -> CoreUiR.string.activity_walk_resume_refused_body
            HikeInterruption.NOT_SAVED -> R.string.interrupted_hike_not_saved
            HikeInterruption.APP_CLOSED -> R.string.interrupted_hike_app_closed
        }

    companion object {
        const val CHANNEL_ID = "openhikes_interrupted_hikes"
        const val RECORDING_NOTIFICATION_ID = 5201
        const val WALK_NOTIFICATION_ID = 5202
    }
}

/** The channel [AndroidInterruptedHikeNotifier] posts on, named in the app's current language. */
internal fun interruptedHikeChannel(context: Context): NotificationChannel = NotificationChannel(
    AndroidInterruptedHikeNotifier.CHANNEL_ID,
    context.getString(R.string.interrupted_hike_channel_name),
    NotificationManager.IMPORTANCE_DEFAULT
).apply {
    description = context.getString(R.string.interrupted_hike_channel_description)
}
