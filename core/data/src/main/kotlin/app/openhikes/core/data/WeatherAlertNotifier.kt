package app.openhikes.core.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.WeatherAlertSummary
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Seam for delivering severe-weather notifications while a hiker is recording or following a trail.
 */
interface WeatherAlertNotifier {
    /**
     * Posts a severe-weather notification and returns `true` when delivered, or `false` when
     * permission is denied, notifications are disabled, or delivery is suppressed.
     *
     * [stillCurrent] is checked after any suspended settings read and before posting so a warning
     * whose outing ended or that cleared while waiting is neither posted nor counted.
     */
    suspend fun notifySevereAlert(
        alert: WeatherAlertSummary,
        placeName: String?,
        stillCurrent: suspend () -> Boolean = { true }
    ): Boolean
}

@Singleton
internal class AndroidWeatherAlertNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val userSettingsRepository: UserSettingsRepository,
    private val launchConfigHolder: LaunchConfigHolder
) : WeatherAlertNotifier {
    private val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(context)

    @SuppressLint("MissingPermission")
    override suspend fun notifySevereAlert(
        alert: WeatherAlertSummary,
        placeName: String?,
        stillCurrent: suspend () -> Boolean
    ): Boolean {
        val deliverable = remindersAllowed() && stillCurrent() && systemAllowsDelivery()
        if (!deliverable) return false
        val title = if (placeName.isNullOrBlank()) {
            context.getString(R.string.weather_alert_title)
        } else {
            context.getString(R.string.weather_alert_title_at_place, placeName)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText("${alert.summary} (${alert.source})")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
        return true
    }

    private suspend fun remindersAllowed(): Boolean {
        if (launchConfigHolder.current.value.isUiTesting) return false
        return try {
            userSettingsRepository.userSettings.first().hikeRemindersEnabled
        } catch (_: IOException) {
            true
        }
    }

    private fun systemAllowsDelivery(): Boolean {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted || !notificationManager.areNotificationsEnabled()) return false
        ensureChannel()
        return context.isNotificationChannelEnabled(CHANNEL_ID)
    }

    private fun ensureChannel() {
        val platformManager = context.getSystemService(NotificationManager::class.java) ?: return
        platformManager.createNotificationChannel(WeatherAlertChannel.create(context))
    }

    companion object {
        const val CHANNEL_ID = WeatherAlertChannel.ID
        internal const val NOTIFICATION_ID = 4201
    }
}

/**
 * The severe-weather channel, named in the app's current language. Posting an alert creates it, and
 * a language change renames it in place (see `NotificationChannelLocalizer`).
 */
object WeatherAlertChannel {
    const val ID = "openhikes_weather_alerts"

    fun create(context: Context): NotificationChannel = NotificationChannel(
        ID,
        context.getString(R.string.weather_alert_channel_name),
        NotificationManager.IMPORTANCE_HIGH
    ).apply {
        description = context.getString(R.string.weather_alert_channel_description)
    }
}
