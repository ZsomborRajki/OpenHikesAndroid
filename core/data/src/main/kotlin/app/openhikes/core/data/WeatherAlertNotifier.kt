package app.openhikes.core.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.OpenedWeatherWarning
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
     * After any suspended settings read, the notifier hands its synchronous final step (the system
     * delivery checks and the post itself) to [postIfCurrent]. The caller runs it only while the
     * warning still stands for the outing that raised it, with no change to its own state in
     * between, and answers `false` otherwise, so a warning whose outing ended or that cleared
     * meanwhile is neither posted nor counted.
     */
    suspend fun notifySevereAlert(
        alert: WeatherAlertSummary,
        placeName: String?,
        postIfCurrent: suspend (post: () -> Boolean) -> Boolean = { post -> post() }
    ): Boolean
}

/**
 * What the severe-weather notification takes from the app around this module: its icon, and where a
 * tap leads.
 */
interface WeatherAlertAppLink {
    @get:DrawableRes
    val smallIcon: Int

    /** Opens the app on [warning], which must stay this notification's own when another is posted. */
    fun openIntent(warning: OpenedWeatherWarning): PendingIntent
}

@Singleton
internal class AndroidWeatherAlertNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val userSettingsRepository: UserSettingsRepository,
    private val launchConfigHolder: LaunchConfigHolder,
    private val appLink: WeatherAlertAppLink
) : WeatherAlertNotifier {
    private val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(context)

    override suspend fun notifySevereAlert(
        alert: WeatherAlertSummary,
        placeName: String?,
        postIfCurrent: suspend (post: () -> Boolean) -> Boolean
    ): Boolean {
        if (!remindersAllowed()) return false
        return postIfCurrent { post(alert, placeName) }
    }

    @SuppressLint("MissingPermission")
    private fun post(alert: WeatherAlertSummary, placeName: String?): Boolean {
        if (!systemAllowsDelivery()) return false
        val place = placeName?.takeUnless { it.isBlank() }
        val plainTitle = context.getString(R.string.weather_alert_title)
        val title = place?.let { context.getString(R.string.weather_alert_title_at_place, it) } ?: plainTitle
        val warning = "${alert.summary} (${alert.source})"
        // A title is one line, cut off where it is long, so expanded the place is in the text.
        val expanded = NotificationCompat.BigTextStyle()
            .setBigContentTitle(plainTitle)
            .bigText(listOfNotNull(warning, place).joinToString("\n"))
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(appLink.smallIcon)
            .setContentTitle(title)
            .setContentText(warning)
            .setStyle(expanded)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(appLink.openIntent(OpenedWeatherWarning(alert.id, alert.severity)))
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
