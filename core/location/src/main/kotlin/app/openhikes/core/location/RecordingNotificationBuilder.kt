package app.openhikes.core.location

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.locationSettingsIntent
import app.openhikes.core.ui.format.HikeMetricsFormatter
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds Android 16.0-safe Live Update notifications using [NotificationCompat.ProgressStyle] and
 * [NotificationCompat.Builder.setRequestPromotedOngoing]. The only controls are Pause and Resume,
 * the way to Android's Location page while Location is off, and *Not Now* while an arrival at a
 * trail is being confirmed: never a Stop.
 */
@Singleton
class RecordingNotificationBuilder @Inject constructor(@ApplicationContext private val context: Context) {
    /**
     * Creates the channel, or renames it into the current language when it exists: recreating a
     * channel under its id changes only its name and description, never the hiker's settings for it.
     */
    fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(recordingChannel(context))
    }

    fun build(payload: LiveUpdatePayload, distanceUnit: DistanceUnit, requestPromoted: Boolean): Notification {
        ensureChannel()
        val distanceText = HikeMetricsFormatter.formatDistance(payload.distanceMeters, distanceUnit)
        val statusLabel = statusText(payload.runState)
        val metricsLine = buildMetricsLine(payload, distanceText, distanceUnit)
        val chipText = shortCriticalText(payload, distanceText)

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(OpenHikesIcons.Hiking)
            .setContentTitle(payload.title.ifBlank { context.getString(R.string.recording_notification_untitled) })
            .setContentText(metricsLine)
            .setSubText(statusLabel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(createOpenAppIntent(payload))
            .setShortCriticalText(chipText)
            // Waiting at the trail is no activity yet: it stays an ordinary ongoing notification.
            .setRequestPromotedOngoing(requestPromoted && payload.runState != LiveUpdateRunState.NEAR_TRAIL)
            .setStyle(buildProgressStyle(payload))

        applyChronometer(builder, payload)
        addControls(builder, payload)
        return builder.build()
    }

    private fun applyChronometer(builder: NotificationCompat.Builder, payload: LiveUpdatePayload) {
        val timerStart = payload.stopwatchStartEpochMillis
        if (timerStart != null) {
            builder.setWhen(timerStart)
                .setShowWhen(true)
                .setUsesChronometer(true)
        } else {
            builder.setShowWhen(false)
                .setUsesChronometer(false)
        }
    }

    private fun addControls(builder: NotificationCompat.Builder, payload: LiveUpdatePayload) {
        val target = validatedTarget(payload) ?: return
        when (payload.runState) {
            LiveUpdateRunState.FINDING_GPS,
            LiveUpdateRunState.RECORDING,
            LiveUpdateRunState.FOLLOWING -> builder.addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(context, OpenHikesIcons.Pause),
                    context.getString(R.string.recording_notification_action_pause),
                    createServiceActionIntent(RecordingForegroundService.ACTION_PAUSE, REQUEST_CODE_PAUSE, target)
                ).build()
            )
            LiveUpdateRunState.AUTO_PAUSED,
            LiveUpdateRunState.PAUSED -> builder.addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(context, OpenHikesIcons.PlayArrow),
                    context.getString(R.string.recording_notification_action_resume),
                    createServiceActionIntent(RecordingForegroundService.ACTION_RESUME, REQUEST_CODE_RESUME, target)
                ).build()
            )
            // The outing goes on by itself, so what the hiker can do about it is the switch itself.
            LiveUpdateRunState.LOCATION_OFF -> builder.addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(context, OpenHikesIcons.MyLocation),
                    context.getString(CoreUiR.string.location_off_turn_on),
                    createLocationSettingsIntent()
                ).build()
            )
            // Waiting at the trail costs GPS: the hiker can end it there and then.
            LiveUpdateRunState.NEAR_TRAIL -> builder.addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(context, OpenHikesIcons.Close),
                    context.getString(R.string.following_notification_action_not_now),
                    createServiceActionIntent(
                        RecordingForegroundService.ACTION_DISMISS_ARRIVAL,
                        REQUEST_CODE_DISMISS_ARRIVAL,
                        target
                    )
                ).build()
            )
            LiveUpdateRunState.SAVING -> Unit
        }
    }

    private fun validatedTarget(payload: LiveUpdatePayload): LiveUpdateActionTarget? {
        val target = payload.actionTarget ?: return null
        return when (payload.runState) {
            LiveUpdateRunState.FINDING_GPS,
            LiveUpdateRunState.RECORDING ->
                (target as? LiveUpdateActionTarget.Recording)?.takeIf { it.sessionId.isNotBlank() }
            LiveUpdateRunState.FOLLOWING ->
                (target as? LiveUpdateActionTarget.Walk)?.takeIf { it.isNamed() }
            LiveUpdateRunState.AUTO_PAUSED,
            LiveUpdateRunState.LOCATION_OFF,
            LiveUpdateRunState.PAUSED -> when (payload.kind) {
                LiveUpdateKind.RECORDING ->
                    (target as? LiveUpdateActionTarget.Recording)?.takeIf { it.sessionId.isNotBlank() }
                LiveUpdateKind.FOLLOWING ->
                    (target as? LiveUpdateActionTarget.Walk)?.takeIf { it.isNamed() }
            }
            LiveUpdateRunState.NEAR_TRAIL -> (target as? LiveUpdateActionTarget.Arrival)?.takeIf {
                it.hikeId.value.isNotBlank() && it.arrivalId.isNotBlank()
            }
            LiveUpdateRunState.SAVING -> null
        }
    }

    private fun LiveUpdateActionTarget.Walk.isNamed(): Boolean = hikeId.value.isNotBlank() && walkId.isNotBlank()

    private fun buildProgressStyle(payload: LiveUpdatePayload): NotificationCompat.ProgressStyle {
        val isActive = payload.runState == LiveUpdateRunState.RECORDING ||
            payload.runState == LiveUpdateRunState.FOLLOWING
        val segmentColor = if (isActive) COLOR_ACTIVE_SEGMENT else COLOR_PAUSED_SEGMENT
        val indeterminate = payload.runState == LiveUpdateRunState.FINDING_GPS ||
            payload.runState == LiveUpdateRunState.SAVING
        val progress = payload.progressPercent?.coerceIn(0, PROGRESS_MAX)
            ?: if (isActive) PROGRESS_MAX else 0

        return NotificationCompat.ProgressStyle()
            .setStyledByProgress(payload.kind == LiveUpdateKind.FOLLOWING)
            .setProgressIndeterminate(indeterminate)
            .setProgress(progress)
            .setProgressSegments(
                listOf(
                    NotificationCompat.ProgressStyle.Segment(PROGRESS_MAX)
                        .setColor(segmentColor)
                )
            )
    }

    private fun statusText(runState: LiveUpdateRunState): String = when (runState) {
        LiveUpdateRunState.FINDING_GPS -> context.getString(R.string.recording_notification_state_finding_gps)
        LiveUpdateRunState.RECORDING -> context.getString(R.string.recording_notification_state_recording)
        LiveUpdateRunState.AUTO_PAUSED -> context.getString(R.string.recording_notification_state_auto_paused)
        LiveUpdateRunState.PAUSED -> context.getString(R.string.recording_notification_state_paused)
        LiveUpdateRunState.LOCATION_OFF -> context.getString(CoreUiR.string.location_off_title)
        LiveUpdateRunState.SAVING -> context.getString(R.string.recording_notification_state_saving)
        LiveUpdateRunState.FOLLOWING -> context.getString(R.string.recording_notification_state_following)
        LiveUpdateRunState.NEAR_TRAIL -> context.getString(R.string.following_notification_state_near_trail)
    }

    private fun buildMetricsLine(payload: LiveUpdatePayload, distanceText: String, distanceUnit: DistanceUnit): String {
        val status = statusText(payload.runState)
        return when {
            // Near the trail there is nothing to measure yet: the line says what happens next.
            payload.runState == LiveUpdateRunState.NEAR_TRAIL ->
                context.getString(R.string.following_notification_near_trail_text)
            payload.kind == LiveUpdateKind.FOLLOWING -> followingMetricsLine(payload, distanceText, status)
            else -> recordingMetricsLine(payload, distanceText, distanceUnit, status)
        }
    }

    private fun followingMetricsLine(payload: LiveUpdatePayload, distanceText: String, status: String): String {
        val remaining = payload.remainingSeconds
        return if (remaining != null && remaining > 0.0) {
            context.getString(
                R.string.following_notification_metrics_with_eta,
                distanceText,
                HikeMetricsFormatter.formatDuration(remaining),
                status
            )
        } else {
            context.getString(R.string.following_notification_metrics_line, distanceText, status)
        }
    }

    private fun recordingMetricsLine(
        payload: LiveUpdatePayload,
        distanceText: String,
        distanceUnit: DistanceUnit,
        status: String
    ): String {
        val gain = payload.elevationGainMeters
        return if (gain != null && gain > 0.0) {
            context.getString(
                R.string.recording_notification_metrics_with_gain,
                distanceText,
                HikeMetricsFormatter.formatElevation(gain, distanceUnit),
                status
            )
        } else {
            context.getString(R.string.recording_notification_metrics_line, distanceText, status)
        }
    }

    private fun shortCriticalText(payload: LiveUpdatePayload, distanceText: String): String = when (payload.runState) {
        LiveUpdateRunState.FINDING_GPS -> context.getString(R.string.recording_notification_chip_gps)
        // The chip has room for a word, and an outing waiting for Location is paused all the same.
        LiveUpdateRunState.LOCATION_OFF,
        LiveUpdateRunState.PAUSED,
        LiveUpdateRunState.AUTO_PAUSED -> context.getString(R.string.recording_notification_chip_paused)
        LiveUpdateRunState.SAVING -> context.getString(R.string.recording_notification_chip_saving)
        LiveUpdateRunState.RECORDING -> distanceText
        LiveUpdateRunState.FOLLOWING -> payload.progressPercent?.let { "$it%" } ?: distanceText
        LiveUpdateRunState.NEAR_TRAIL -> context.getString(R.string.following_notification_state_near_trail)
    }

    private fun createOpenAppIntent(payload: LiveUpdatePayload): PendingIntent {
        val launchIntent = context.notificationOpenIntent()
        if (payload.kind == LiveUpdateKind.FOLLOWING && payload.hikeId != null) {
            launchIntent.putExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID, payload.hikeId)
            (payload.actionTarget as? LiveUpdateActionTarget.Arrival)?.let {
                // Extras do not distinguish PendingIntents. Keep FLAG_UPDATE_CURRENT from
                // redirecting a retained tap to a later arrival, even on the same trail.
                launchIntent.identifier = it.arrivalId
                launchIntent.putExtra(RecordingForegroundService.EXTRA_ARRIVAL_ID, it.arrivalId)
            }
        } else {
            launchIntent.putExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING, true)
        }
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN_APP,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Android's own Location page, which only a tap opens; from the lock screen Android asks to unlock first. */
    private fun createLocationSettingsIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_CODE_LOCATION_SETTINGS,
        locationSettingsIntent(),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun createServiceActionIntent(
        action: String,
        requestCode: Int,
        target: LiveUpdateActionTarget
    ): PendingIntent {
        // The outing is the intent's data as well as its extras, so FLAG_UPDATE_CURRENT never
        // rewrites the action an earlier outing's notification still holds.
        val intent = NotificationActionDispatch.writeTarget(
            Intent(context, RecordingForegroundService::class.java).setAction(action),
            target
        )
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val CHANNEL_ID = "openhikes_recording_live"
        const val NOTIFICATION_ID = 3001
        private const val PROGRESS_MAX = 100
        private const val REQUEST_CODE_OPEN_APP = 3100
        private const val REQUEST_CODE_PAUSE = 3101
        private const val REQUEST_CODE_RESUME = 3102
        private const val REQUEST_CODE_DISMISS_ARRIVAL = 3103
        private const val REQUEST_CODE_LOCATION_SETTINGS = 3104
        private val COLOR_ACTIVE_SEGMENT = Color.rgb(27, 127, 59)
        private val COLOR_PAUSED_SEGMENT = Color.rgb(120, 128, 122)
    }
}

/** The recording channel, named in the app's current language. */
internal fun recordingChannel(context: Context): NotificationChannel = NotificationChannel(
    RecordingNotificationBuilder.CHANNEL_ID,
    context.getString(R.string.recording_notification_channel_name),
    NotificationManager.IMPORTANCE_LOW
).apply {
    description = context.getString(R.string.recording_notification_channel_description)
    setShowBadge(false)
    enableVibration(false)
    setSound(null, null)
}
