package app.openhikes.core.location

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordingNotificationApi35Test {
    private lateinit var context: Context
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clock = TestClock()
    }

    @Test
    fun android15UsesOrdinaryOngoingNotificationWithoutPromotion() {
        val androidPoster = AndroidNotificationPoster(context)
        assertThat(androidPoster.canPostPromotedNotifications()).isFalse()

        val recordingPoster = object : NotificationPoster {
            val posted = mutableListOf<Notification>()
            override fun canPostPromotedNotifications(): Boolean = androidPoster.canPostPromotedNotifications()
            override fun post(notificationId: Int, notification: Notification) {
                posted += notification
            }
            override fun cancel(notificationId: Int) = Unit
        }
        val controller = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(context),
            poster = recordingPoster,
            clock = clock
        )

        controller.onRecordingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = "rec-api35",
                title = "Android 15 Walk",
                runState = LiveUpdateRunState.RECORDING,
                distanceMeters = 320.0,
                timerStartEpochMillis = clock.now().toEpochMilli()
            )
        )

        val notification = recordingPoster.posted.single()
        assertThat(notification.channelId).isEqualTo(RecordingNotificationBuilder.CHANNEL_ID)
        assertThat(notification.flags and Notification.FLAG_ONGOING_EVENT).isNotEqualTo(0)
        assertThat(notification.extras.getBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING)).isFalse()
        assertThat(NotificationCompat.getActionCount(notification)).isEqualTo(1)
        assertThat(NotificationCompat.getAction(notification, 0)?.title?.toString()).isEqualTo("Pause")
    }
}
