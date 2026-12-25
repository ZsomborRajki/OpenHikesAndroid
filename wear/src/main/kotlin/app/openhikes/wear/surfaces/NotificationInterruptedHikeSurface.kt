package app.openhikes.wear.surfaces

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.text.format.DateFormat
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.ui.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Tells the hiker that a hike on this watch waits for them, in the words of the Record screen it
 * opens. It only shows and opens: Continue, Save, and Discard stay on that screen, and opening it
 * leaves the notification up until one of them is done. It is no ongoing activity: nothing records.
 *
 * It alerts once for each hike. The tile and the phone's messages start the app's process many times
 * while a hike may wait, and each start posts the notification again, for a hiker who swiped it away
 * may still think the hike lost; but it comes back without a sound or a tap on the wrist. A file kept
 * from the first alert until the hike is settled says so to the processes after this one.
 */
class NotificationInterruptedHikeSurface @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : InterruptedHikeSurface {
    private val notifications = NotificationManagerCompat.from(context)

    override suspend fun show(waiting: WatchRecordingState): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED ||
            !ensureChannel()
        ) {
            return false
        }
        val hasAlerted = withContext(ioDispatcher) { alertedFile().exists() }
        notifications.notify(NOTIFICATION_ID, notification(waiting, isSilent = hasAlerted))
        withContext(ioDispatcher) {
            try {
                alertedFile().createNewFile()
            } catch (_: IOException) {
                // The watch's storage is full: the next process alerts again, which loses nothing.
            }
        }
        return true
    }

    override suspend fun hide() {
        notifications.cancel(NOTIFICATION_ID)
        withContext(ioDispatcher) { alertedFile().delete() }
    }

    private fun alertedFile() = File(context.noBackupFilesDir, ALERTED_FILE)

    private fun notification(waiting: WatchRecordingState, isSilent: Boolean): Notification {
        val title = if (waiting is WatchRecordingState.Unsaved) {
            R.string.record_unsaved_title
        } else {
            R.string.record_interrupted_title
        }
        val text = when (waiting) {
            is WatchRecordingState.Interrupted ->
                context.getString(R.string.record_interrupted_body, timeOfDay(waiting.stoppedAtEpochMillis))
            is WatchRecordingState.Unsaved -> context.getString(R.string.record_refusal_storage)
            else -> context.getString(R.string.record_unreadable_body)
        }
        val openRecord = PendingIntent.getActivity(
            context,
            REQUEST_OPEN_INTERRUPTED,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_RECORD, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hiking_24)
            .setContentTitle(context.getString(title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(isSilent)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setContentIntent(openRecord)
            .build()
    }

    private fun timeOfDay(epochMillis: Long): String = WatchFigureFormatter.timeOfDay(
        epochMillis = epochMillis,
        nowEpochMillis = clock.nowEpochMillis(),
        zone = ZoneId.systemDefault(),
        locale = context.resources.figureLocale,
        is24Hour = DateFormat.is24HourFormat(context)
    )

    /**
     * Its own channel, which may alert: the recording's is a quiet one, for what the hiker knows.
     * `false` when the hiker turned it off: a post would be dropped, and must not count as the hike's
     * alert.
     */
    private fun ensureChannel(): Boolean {
        notifications.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.record_interrupted_title))
                .build()
        )
        val importance = notifications.getNotificationChannelCompat(CHANNEL_ID)?.importance
        return importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    companion object {
        const val CHANNEL_ID = "interrupted_hike"
        const val NOTIFICATION_ID = 9304
        private const val ALERTED_FILE = "interrupted-hike-alerted"
        private const val REQUEST_OPEN_INTERRUPTED = 3
    }
}
