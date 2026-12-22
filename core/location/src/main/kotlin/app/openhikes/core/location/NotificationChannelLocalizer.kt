package app.openhikes.core.location

import android.app.NotificationManager
import android.content.Context
import app.openhikes.core.data.WeatherAlertChannel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Renames the notification channels OpenHikes already created into the app's current language.
 *
 * Android keeps the name a channel was created with, so after a language change the system's
 * notification settings would list the old names until each channel happened to post again.
 * Recreating a channel under its id changes only its name and description: whether the hiker
 * turned it off, its sound and its importance all stay. Channels never created are left alone, so
 * a language change does not make settings list a kind of notification the hiker has not had.
 */
@Singleton
class NotificationChannelLocalizer @Inject constructor(@ApplicationContext private val context: Context) {
    fun refreshExistingChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        listOf(recordingChannel(context), interruptedHikeChannel(context), WeatherAlertChannel.create(context))
            .plus(reminderChannels(context))
            .filter { manager.getNotificationChannel(it.id) != null }
            .forEach(manager::createNotificationChannel)
    }
}
