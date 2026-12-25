package app.openhikes.wear.surfaces

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class NotificationOngoingRecordingSurfaceTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun active(state: WatchPhoneRecordingState) = WatchPhoneLinkState().received(
        WatchPhoneRecording(
            state = state,
            elapsedSeconds = 90.0,
            distanceMeters = 1_260.0,
            distanceUnit = DistanceUnit.METRIC,
            updatedAtEpochMillis = 1L
        ),
        atMonotonicMillis = 10_000L
    ).display as WatchPhoneRecordingDisplay.Active

    @Test
    fun aRecordingHikeIsShownAsALocalOngoingNotificationAndWithdrawnAfter() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val surface = NotificationOngoingRecordingSurface(context)

        surface.show(active(WatchPhoneRecordingState.RECORDING), DistanceUnit.METRIC)

        val notification = shadowOf(manager).allNotifications.single()
        assertThat(notification.flags and Notification.FLAG_ONGOING_EVENT).isNotEqualTo(0)
        assertThat(notification.flags and Notification.FLAG_LOCAL_ONLY).isNotEqualTo(0)
        assertThat(notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Recording on your phone")
        assertThat(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).isEqualTo("1.3\u00A0km")
        assertThat(notification.category).isEqualTo(Notification.CATEGORY_WORKOUT)

        surface.show(active(WatchPhoneRecordingState.PAUSED), DistanceUnit.METRIC)
        assertThat(
            shadowOf(manager).allNotifications.single().extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        ).isEqualTo("Paused on your phone")

        // The unit asked for, whatever unit came with the reading.
        surface.show(active(WatchPhoneRecordingState.PAUSED), DistanceUnit.IMPERIAL)
        assertThat(
            shadowOf(manager).allNotifications.single().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        ).isEqualTo("0.8\u00A0mi")

        surface.hide()
        assertThat(shadowOf(manager).allNotifications).isEmpty()
    }

    @Test
    fun withoutNotificationPermissionNothingIsPosted() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        NotificationOngoingRecordingSurface(context)
            .show(active(WatchPhoneRecordingState.RECORDING), DistanceUnit.METRIC)

        assertThat(shadowOf(manager).allNotifications).isEmpty()
    }
}
