package app.openhikes.core.location

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.WeatherAlertChannel
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de")
class NotificationChannelLocalizerTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Test
    fun aChannelMadeInAnotherLanguageTakesTheCurrentOnesNameAndNoOtherChannelAppears() {
        // Made while OpenHikes was still in English.
        manager.createNotificationChannel(
            NotificationChannel(
                RecordingNotificationBuilder.CHANNEL_ID,
                "Live Trail Recording",
                NotificationManager.IMPORTANCE_LOW
            )
        )

        NotificationChannelLocalizer(context).refreshExistingChannels()

        val recording = manager.getNotificationChannel(RecordingNotificationBuilder.CHANNEL_ID)
        assertThat(recording.name.toString()).isEqualTo("Live-Aufzeichnung")
        assertThat(recording.importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)
        // Never created, so not listed in settings just because the language changed.
        assertThat(manager.getNotificationChannel(AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID)).isNull()
        assertThat(manager.getNotificationChannel(AndroidHikeReminderNotifier.CHANNEL_ACTIVITY_ID)).isNull()
        assertThat(manager.getNotificationChannel(WeatherAlertChannel.ID)).isNull()
    }

    @Test
    fun theOtherChannelsAreRenamedOnceTheyExist() {
        manager.createNotificationChannel(
            NotificationChannel(
                AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID,
                "Trail Safety Alerts",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        manager.createNotificationChannel(
            NotificationChannel(WeatherAlertChannel.ID, "Weather warnings", NotificationManager.IMPORTANCE_HIGH)
        )
        manager.createNotificationChannel(
            NotificationChannel(
                AndroidInterruptedHikeNotifier.CHANNEL_ID,
                "Interrupted Hikes",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )

        NotificationChannelLocalizer(context).refreshExistingChannels()

        assertThat(manager.getNotificationChannel(AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID).name.toString())
            .isEqualTo("Sicherheitshinweise unterwegs")
        assertThat(manager.getNotificationChannel(WeatherAlertChannel.ID).name.toString())
            .isEqualTo("Wetterwarnungen")
        assertThat(manager.getNotificationChannel(AndroidInterruptedHikeNotifier.CHANNEL_ID).name.toString())
            .isEqualTo("Unterbrochene Wanderungen")
    }
}
