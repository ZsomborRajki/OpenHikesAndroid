package app.openhikes.wear.surfaces

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.ui.MainActivity
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class NotificationInterruptedHikeSurfaceTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val interrupted = WatchRecordingState.Interrupted(1_260.0, START_MILLIS)

    /** The surface of one run of the app's process. */
    private fun TestScope.surface() =
        NotificationInterruptedHikeSurface(context, TestClock(START_MILLIS), UnconfinedTestDispatcher(testScheduler))

    private fun posted(): Notification = shadowOf(manager).allNotifications.single()

    private fun Notification.words(key: String) = extras.getCharSequence(key).toString()

    private val Notification.isSilent: Boolean
        get() = groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY

    @Test
    fun itSaysTheHikeIsKeptOpensTheRecordScreenAndGoesOnlyWhenWithdrawn() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val surface = surface()

        surface.show(interrupted)

        val notification = posted()
        assertThat(notification.words(Notification.EXTRA_TITLE)).isEqualTo("Hike interrupted")
        assertThat(notification.words(Notification.EXTRA_TEXT)).startsWith("Recording stopped at ")
        assertThat(notification.words(Notification.EXTRA_TEXT)).endsWith("Everything before then is kept.")
        val opened = shadowOf(notification.contentIntent)
        assertThat(opened.isActivity).isTrue()
        assertThat(opened.savedIntent.component?.className).isEqualTo(MainActivity::class.java.name)
        assertThat(opened.savedIntent.getBooleanExtra(MainActivity.EXTRA_OPEN_RECORD, false)).isTrue()
        // It decides nothing itself, stays while the hiker has not chosen, and never goes to the phone.
        assertThat(notification.actions).isNull()
        assertThat(notification.flags and Notification.FLAG_AUTO_CANCEL).isEqualTo(0)
        assertThat(notification.flags and Notification.FLAG_LOCAL_ONLY).isNotEqualTo(0)

        surface.hide()
        assertThat(shadowOf(manager).allNotifications).isEmpty()
    }

    @Test
    fun anUnreadableAndAnUnsavedHikeAreToldInTheRecordScreensWords() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val surface = surface()

        surface.show(WatchRecordingState.Unreadable())
        assertThat(posted().words(Notification.EXTRA_TITLE)).isEqualTo("Hike interrupted")
        assertThat(posted().words(Notification.EXTRA_TEXT)).startsWith("This watch can’t read the interrupted hike")

        surface.show(WatchRecordingState.Unsaved(1_260.0))
        assertThat(posted().words(Notification.EXTRA_TITLE)).isEqualTo("Hike not saved")
        assertThat(posted().words(Notification.EXTRA_TEXT)).startsWith("This watch is out of storage.")
    }

    @Test
    fun itAlertsOnceForEachHikeThatWaitsHoweverOftenTheProcessStarts() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        surface().show(interrupted)
        assertThat(posted().isSilent).isFalse()
        assertThat(manager.getNotificationChannel(posted().channelId).importance)
            .isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)

        // Swiped away, or taken down by a restart of the watch, with the hike still waiting.
        manager.cancelAll()
        surface().show(interrupted)
        assertThat(posted().isSilent).isTrue()

        // Settled, and another hike interrupted later.
        surface().hide()
        surface().show(interrupted)
        assertThat(posted().isSilent).isFalse()
    }

    @Test
    fun aHikeFoundBeforeNotificationsAreAllowedIsToldInTheSameProcessOnceTheyAre() = runTest {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val sync = processWithAHikeWaiting()
        assertThat(shadowOf(manager).allNotifications).isEmpty()

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        sync.retryNotification()
        runCurrent()

        assertThat(posted().isSilent).isFalse()
    }

    @Test
    fun aChannelTheHikerTurnedOffPostsNothingAndLeavesTheHikesAlertForWhenItIsOnAgain() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val channel = NotificationInterruptedHikeSurface.CHANNEL_ID
        manager.createNotificationChannel(
            NotificationChannel(channel, "Hike interrupted", NotificationManager.IMPORTANCE_NONE)
        )
        val sync = processWithAHikeWaiting()
        assertThat(shadowOf(manager).allNotifications).isEmpty()

        // As the watch's settings turn it on: an app cannot raise its own channel.
        manager.getNotificationChannel(channel).importance = NotificationManager.IMPORTANCE_DEFAULT
        sync.retryNotification()
        runCurrent()

        assertThat(posted().isSilent).isFalse()
    }

    /** The app's process with [interrupted] found in its journal, and the real notification. */
    private fun TestScope.processWithAHikeWaiting(): WatchSurfacesSync {
        val ongoing = object : OngoingRecordingSurface {
            override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) = Unit

            override fun hide() = Unit
        }
        val phone = PhoneRecordingRepository(FakeWearableMessageLink(), TestClock(START_MILLIS), backgroundScope)
        val sync = WatchSurfacesSync(
            phone,
            MutableStateFlow(interrupted),
            ongoing,
            surface(),
            FakeWatchDistanceUnitSource(),
            {},
            backgroundScope
        )
        sync.start()
        runCurrent()
        return sync
    }
}
