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
     */
    suspend fun notifySevereAlert(alert: WeatherAlertSummary, placeName: String?): Boolean
}

@Singleton
internal class AndroidWeatherAlertNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val userSettingsRepository: UserSettingsRepository,
    private val launchConfigHolder: LaunchConfigHolder
) : WeatherAlertNotifier {
    private val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(context)

    @SuppressLint("MissingPermission")
    override suspend fun notifySevereAlert(alert: WeatherAlertSummary, placeName: String?): Boolean {
        if (!canDeliverAlert()) return false
        ensureChannel()
        val title = if (placeName.isNullOrBlank()) {
            "Severe weather warning"
        } else {
            "Severe weather warning — $placeName"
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

    private suspend fun canDeliverAlert(): Boolean {
        if (launchConfigHolder.current.value.isUiTesting) return false
        val remindersEnabled = try {
            userSettingsRepository.userSettings.first().hikeRemindersEnabled
        } catch (_: IOException) {
            true
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        return remindersEnabled && granted && notificationManager.areNotificationsEnabled()
    }

    private fun ensureChannel() {
        val platformManager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = CHANNEL_DESCRIPTION
        }
        platformManager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "openhikes_weather_alerts"
        private const val CHANNEL_NAME = "Weather warnings"
        private const val CHANNEL_DESCRIPTION = "Severe weather alerts while recording or following a trail"
        private const val NOTIFICATION_ID = 4201
    }
}
