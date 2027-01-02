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
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.OpenedWeatherWarning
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
     * Posts [warning]'s notification and returns `true` when delivered, or `false` when
     * permission is denied, notifications are disabled, or delivery is suppressed. Android takes the
     * notification down when the warning ends, whether or not the app is running then.
     *
     * After any suspended settings read, the notifier hands its synchronous final step (the system
     * delivery checks and the post itself) to [postIfCurrent]. The caller runs it only while the
     * warning still stands for the outing that raised it, with no change to its own state in
     * between, and answers `false` otherwise, so a warning whose outing ended or that cleared
     * meanwhile is neither posted nor counted.
     */
    suspend fun notifySevereAlert(
        warning: OpenedWeatherWarning,
        postIfCurrent: suspend (post: () -> Boolean) -> Boolean = { post -> post() }
    ): Boolean

    /**
     * Makes the severe-weather notification [warning]'s, with its end, without alerting again. One
     * that is no longer up, because the hiker dismissed or opened it, stays away.
     */
    fun update(warning: OpenedWeatherWarning) = Unit

    /** Takes the severe-weather notification down, whichever process posted it. */
    fun withdraw() = Unit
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
    private val appLink: WeatherAlertAppLink,
    private val clock: OpenHikesClock
) : WeatherAlertNotifier {
    private val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(context)

    override suspend fun notifySevereAlert(
        warning: OpenedWeatherWarning,
        postIfCurrent: suspend (post: () -> Boolean) -> Boolean
    ): Boolean {
        if (!remindersAllowed()) return false
        return postIfCurrent { post(warning) }
    }

    override fun update(warning: OpenedWeatherWarning) {
        if (notificationManager.activeNotifications.any { it.id == NOTIFICATION_ID }) show(warning, isUpdate = true)
    }

    override fun withdraw() = notificationManager.cancel(NOTIFICATION_ID)

    private fun post(warning: OpenedWeatherWarning): Boolean = systemAllowsDelivery() && show(warning, isUpdate = false)

    /** Answers `false`, and shows nothing, for a warning that is over: Android reads no time left as no timeout. */
    @SuppressLint("MissingPermission")
    private fun show(warning: OpenedWeatherWarning, isUpdate: Boolean): Boolean {
        val now = clock.nowEpochMillis()
        val millisLeft = warning.endAt(now) - now
        if (millisLeft <= 0) return false
        val place = warning.placeName?.takeUnless { it.isBlank() }
        val plainTitle = context.getString(R.string.weather_alert_title)
        val title = place?.let { context.getString(R.string.weather_alert_title_at_place, it) } ?: plainTitle
        val text = "${warning.alert.summary} (${warning.alert.source})"
        // A title is one line, cut off where it is long, so expanded the place is in the text. Android
        // shows at most ten lines there, fewer in large type: the place comes last, and short.
        val expanded = NotificationCompat.BigTextStyle()
            .setBigContentTitle(plainTitle)
            .bigText(listOfNotNull(text, place?.let(::shortened)).joinToString("\n"))
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(appLink.smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(expanded)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            // Alerting only once is not enough: dismissed just before an update, it would ring as a new one.
            .setSilent(isUpdate)
            .setTimeoutAfter(millisLeft)
            .setContentIntent(appLink.openIntent(warning))
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
        return true
    }

    private fun shortened(place: String): String {
        val whole = place.trim()
        val short = BoundedText.bounded(whole, PLACE_CHARACTERS, PLACE_CHARACTERS * UTF8_BYTES_PER_CHARACTER)
        return if (short == null || short == whole) whole else "$short…"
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
        private const val PLACE_CHARACTERS = 40
        private const val UTF8_BYTES_PER_CHARACTER = 4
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
