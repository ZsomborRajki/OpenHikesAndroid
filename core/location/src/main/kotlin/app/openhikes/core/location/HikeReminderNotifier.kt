package app.openhikes.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.isNotificationChannelEnabled
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminder
import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import app.openhikes.core.model.HikeReminderUrgency
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.is24HourClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Seam separating hike-reminder policy from Android's [NotificationManagerCompat] delivery.
 */
interface HikeReminderNotifier {
    /**
     * Returns `true` when notification permission and system notification settings allow delivery.
     */
    suspend fun canPost(): Boolean

    /**
     * Returns `true` when [canPost] holds and the destination notification channel for [kind]
     * is not blocked by the user.
     */
    suspend fun canPost(kind: HikeReminderKind): Boolean = canPost()

    /**
     * Posts (or schedules, when [HikeReminder.delayMillis] > 0) a hike reminder notification,
     * replacing any earlier notification of the same [HikeReminderKind].
     *
     * Returns `false` if permission or system delivery refused the request.
     */
    suspend fun post(reminder: HikeReminder, distanceUnit: DistanceUnit, timeZoneId: String? = null): Boolean

    /**
     * Cancels any scheduled and delivered notification for [kind].
     */
    fun withdraw(kind: HikeReminderKind)
}

/**
 * Rendered user-facing notification copy and optional target hike for tapping the reminder body.
 */
data class FormattedHikeReminder(val title: String, val body: String, val hikeId: HikeId?)

/**
 * Formats typed [HikeReminderPayload] instances into localized American English notification copy
 * using the hiker's preferred [DistanceUnit] and [ZoneId].
 */
object HikeReminderFormatter {
    private const val MILLIS_PER_SECOND = 1_000.0
    private const val UNKNOWN_DISTANCE = "—"

    fun format(
        context: Context,
        reminder: HikeReminder,
        distanceUnit: DistanceUnit,
        timeZoneId: String? = null,
        locale: Locale = Locale.getDefault(),
        is24Hour: Boolean = context.is24HourClock()
    ): FormattedHikeReminder = when (val payload = reminder.payload) {
        is HikeReminderPayload.ResumeRecording -> FormattedHikeReminder(
            title = context.getString(R.string.reminder_resume_recording_title),
            body = context.getString(
                R.string.reminder_resume_recording_body,
                formatDurationMillis(payload.pausedForMillis),
                formatDistance(payload.movedMeters, distanceUnit, locale)
            ),
            hikeId = null
        )
        is HikeReminderPayload.ResumeWalk -> FormattedHikeReminder(
            title = context.getString(R.string.reminder_resume_walk_title),
            body = context.getString(
                R.string.reminder_resume_walk_body,
                payload.trailTitle.ifBlank { context.getString(R.string.reminder_resume_walk_fallback_subject) },
                formatDistance(payload.movedMeters, distanceUnit, locale)
            ),
            hikeId = payload.hikeId
        )
        is HikeReminderPayload.LeftTheTrail -> FormattedHikeReminder(
            title = context.getString(R.string.reminder_left_trail_title),
            body = context.getString(
                R.string.reminder_left_trail_body,
                formatDistance(payload.offRouteMeters, distanceUnit, locale),
                payload.trailTitle.ifBlank { context.getString(R.string.reminder_trail_fallback_subject) }
            ),
            hikeId = payload.hikeId
        )
        is HikeReminderPayload.AfterDark -> {
            val zone = resolveZone(timeZoneId)
            FormattedHikeReminder(
                title = context.getString(R.string.reminder_after_dark_title),
                body = context.getString(
                    R.string.reminder_after_dark_body,
                    payload.trailTitle.ifBlank { context.getString(R.string.reminder_trail_fallback_subject) },
                    HikeMetricsFormatter.formatTimeOfDay(payload.finishAtEpochMillis, locale, zone, is24Hour),
                    HikeMetricsFormatter.formatTimeOfDay(payload.civilDuskEpochMillis, locale, zone, is24Hour)
                ),
                hikeId = payload.hikeId
            )
        }
        is HikeReminderPayload.LongAutoPause -> FormattedHikeReminder(
            title = context.getString(R.string.reminder_long_auto_pause_title),
            body = context.getString(
                R.string.reminder_long_auto_pause_body,
                formatDurationMillis(payload.pausedForMillis)
            ),
            hikeId = null
        )
        is HikeReminderPayload.PauseRecording -> FormattedHikeReminder(
            title = context.getString(R.string.reminder_pause_recording_title),
            body = context.getString(
                R.string.reminder_pause_recording_body,
                formatDurationMillis(payload.stillForMillis)
            ),
            hikeId = null
        )
    }

    private fun formatDistance(meters: Double, unit: DistanceUnit, locale: Locale): String = if (meters.isFinite()) {
        HikeMetricsFormatter.formatDistance(meters, unit, locale)
    } else {
        UNKNOWN_DISTANCE
    }

    private fun formatDurationMillis(millis: Long): String =
        HikeMetricsFormatter.formatDuration(millis.coerceAtLeast(0L) / MILLIS_PER_SECOND)

    private fun resolveZone(timeZoneId: String?): ZoneId = timeZoneId?.let {
        runCatching { ZoneId.of(it) }.getOrNull()
    } ?: ZoneId.systemDefault()
}

/**
 * Production [HikeReminderNotifier] posting high-priority safety alerts and standard activity
 * reminders on separate Android notification channels. Pause acts in the background, and Resume
 * opens the app ([HikeReminderResumeScreen]).
 */
@Singleton
internal class AndroidHikeReminderNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val launchConfigHolder: LaunchConfigHolder,
    private val resumeScreen: HikeReminderResumeScreen,
    @ApplicationScope private val applicationScope: CoroutineScope
) : HikeReminderNotifier {
    private data class PendingDelayedPost(val token: Any, val job: Job)

    private val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(context)
    private val pendingLock = Any()
    private val pendingDelayedJobs = LinkedHashMap<HikeReminderKind, PendingDelayedPost>()

    override suspend fun canPost(): Boolean {
        if (launchConfigHolder.current.value.isUiTesting) return false
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        return granted && notificationManager.areNotificationsEnabled()
    }

    override suspend fun canPost(kind: HikeReminderKind): Boolean = canPost() && isChannelEnabled(channelIdFor(kind))

    override suspend fun post(reminder: HikeReminder, distanceUnit: DistanceUnit, timeZoneId: String?): Boolean {
        cancelDelayedJob(reminder.kind)
        if (!canPost(reminder.kind)) return false
        val delayMillis = reminder.delayMillis
        synchronized(pendingLock) {
            pendingDelayedJobs.remove(reminder.kind)?.job?.cancel()
            if (delayMillis != null && delayMillis > 0L) {
                scheduleDelayedPostLocked(reminder, distanceUnit, timeZoneId, delayMillis)
            } else {
                deliverNow(reminder, distanceUnit, timeZoneId)
            }
        }
        return true
    }

    override fun withdraw(kind: HikeReminderKind) {
        synchronized(pendingLock) {
            pendingDelayedJobs.remove(kind)?.job?.cancel()
            notificationManager.cancel(kind.notificationId)
        }
    }

    private fun scheduleDelayedPostLocked(
        reminder: HikeReminder,
        distanceUnit: DistanceUnit,
        timeZoneId: String?,
        delayMillis: Long
    ) {
        val token = Any()
        val job = applicationScope.launch(start = CoroutineStart.LAZY) {
            delay(delayMillis)
            val allowed = canPost(reminder.kind)
            synchronized(pendingLock) {
                if (pendingDelayedJobs[reminder.kind]?.token === token) {
                    pendingDelayedJobs.remove(reminder.kind)
                    if (allowed) {
                        deliverNow(reminder, distanceUnit, timeZoneId)
                    }
                }
            }
        }
        pendingDelayedJobs[reminder.kind] = PendingDelayedPost(token = token, job = job)
        job.start()
    }

    private fun cancelDelayedJob(kind: HikeReminderKind) {
        synchronized(pendingLock) {
            pendingDelayedJobs.remove(kind)?.job?.cancel()
        }
    }

    private fun channelIdFor(kind: HikeReminderKind): String =
        if (kind.urgency == HikeReminderUrgency.HIGH_SAFETY) CHANNEL_SAFETY_ID else CHANNEL_ACTIVITY_ID

    private fun isChannelEnabled(channelId: String): Boolean {
        ensureChannels()
        return context.isNotificationChannelEnabled(channelId)
    }

    @SuppressLint("MissingPermission")
    private fun deliverNow(reminder: HikeReminder, distanceUnit: DistanceUnit, timeZoneId: String?) {
        ensureChannels()
        val notification = buildNotification(reminder, distanceUnit, timeZoneId)
        notificationManager.notify(reminder.kind.notificationId, notification)
    }

    internal fun buildNotification(
        reminder: HikeReminder,
        distanceUnit: DistanceUnit,
        timeZoneId: String?
    ): Notification {
        val formatted = HikeReminderFormatter.format(context, reminder, distanceUnit, timeZoneId)
        val isSafety = reminder.kind.urgency == HikeReminderUrgency.HIGH_SAFETY
        val channelId = channelIdFor(reminder.kind)
        val priority = if (isSafety) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT
        val category = if (isSafety) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(OpenHikesIcons.Hiking)
            .setContentTitle(formatted.title)
            .setContentText(formatted.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(formatted.body))
            .setPriority(priority)
            .setCategory(category)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(createOpenAppIntent(reminder.kind, formatted.hikeId))

        reminder.kind.action?.let { action ->
            val iconRes = when (action) {
                HikeReminderAction.PAUSE -> OpenHikesIcons.Pause
                HikeReminderAction.RESUME -> OpenHikesIcons.PlayArrow
            }
            val actionTitle = when (action) {
                HikeReminderAction.PAUSE -> context.getString(R.string.recording_notification_action_pause)
                HikeReminderAction.RESUME -> context.getString(R.string.recording_notification_action_resume)
            }
            builder.addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(context, iconRes),
                    actionTitle,
                    createActionIntent(reminder, action)
                ).build()
            )
        }
        return builder.build()
    }

    /** Creates both channels, or renames them into the current language: see [reminderChannels]. */
    private fun ensureChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        reminderChannels(context).forEach(manager::createNotificationChannel)
    }

    private fun createOpenAppIntent(kind: HikeReminderKind, hikeId: HikeId?): PendingIntent {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent().setPackage(context.packageName)
        when (kind) {
            HikeReminderKind.AFTER_DARK,
            HikeReminderKind.LEFT_THE_TRAIL,
            HikeReminderKind.RESUME_WALK -> if (hikeId != null) {
                launchIntent.putExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID, hikeId.value)
            }
            HikeReminderKind.LONG_AUTO_PAUSE,
            HikeReminderKind.PAUSE_RECORDING,
            HikeReminderKind.RESUME_RECORDING -> {
                launchIntent.putExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING, true)
            }
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN_BASE + kind.ordinal,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** The button's intent names the outing the reminder is about, the only one it may act on. */
    private fun createActionIntent(reminder: HikeReminder, action: HikeReminderAction): PendingIntent {
        val requestCode = REQUEST_CODE_ACTION_BASE + reminder.kind.ordinal
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return when (action) {
            HikeReminderAction.PAUSE -> {
                val intent = Intent(context, HikeReminderActionReceiver::class.java)
                    .setAction(HikeReminderActionReceiver.ACTION_REMINDER_BUTTON)
                    .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_KIND, reminder.kind.storageKey)
                    .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_ACTION, action.wireValue)
                reminder.target?.let { NotificationActionDispatch.writeTarget(intent, it) }
                PendingIntent.getBroadcast(context, requestCode, intent, flags)
            }
            HikeReminderAction.RESUME ->
                PendingIntent.getActivity(context, requestCode, resumeScreen.intentFor(reminder.target), flags)
        }
    }

    companion object {
        const val CHANNEL_SAFETY_ID = "openhikes_hike_safety_alerts"
        const val CHANNEL_ACTIVITY_ID = "openhikes_hike_reminders"
        private const val REQUEST_CODE_OPEN_BASE = 4300
        private const val REQUEST_CODE_ACTION_BASE = 4400
    }
}

/**
 * The reminder channels, named in the app's current language. Recreating a channel under its id
 * changes only its name and description, never the hiker's settings for it.
 */
internal fun reminderChannels(context: Context): List<NotificationChannel> = listOf(
    NotificationChannel(
        AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID,
        context.getString(R.string.reminder_channel_safety_name),
        NotificationManager.IMPORTANCE_HIGH
    ).apply {
        description = context.getString(R.string.reminder_channel_safety_description)
    },
    NotificationChannel(
        AndroidHikeReminderNotifier.CHANNEL_ACTIVITY_ID,
        context.getString(R.string.reminder_channel_activity_name),
        NotificationManager.IMPORTANCE_DEFAULT
    ).apply {
        description = context.getString(R.string.reminder_channel_activity_description)
    }
)
