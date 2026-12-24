package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidInterruptedHikeNotifierTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notifier = AndroidInterruptedHikeNotifier(context)

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val activity = ComponentName(context, "app.openhikes.MainActivity")
        shadowOf(context.packageManager).addActivityIfNotPresent(activity)
        shadowOf(context.packageManager).addIntentFilterForActivity(
            activity,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        )
    }

    @Test
    fun aRecordingIsOneDismissibleNotificationThatOpensTheRecordingScreenAndDoesNothingElse() {
        notifier.tell(InterruptedHike(HikeInterruption.NOT_WRITTEN))
        notifier.tell(InterruptedHike(HikeInterruption.STORAGE_FULL))

        val shown = shown().single()
        assertThat(shown.text(NotificationCompat.EXTRA_TITLE)).isEqualTo("Recording stopped")
        assertThat(shown.text(NotificationCompat.EXTRA_BIG_TEXT))
            .isEqualTo("This phone is out of storage. What was already saved is kept.")
        assertThat(shown.flags and Notification.FLAG_AUTO_CANCEL).isNotEqualTo(0)
        // Two that tell of the same end at once alert the hiker once.
        assertThat(shown.flags and Notification.FLAG_ONLY_ALERT_ONCE).isNotEqualTo(0)
        assertThat(shown.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR)).isEqualTo(0)
        assertThat(NotificationCompat.getActionCount(shown)).isEqualTo(0)
        val opened = shadowOf(shown.contentIntent).savedIntent
        assertThat(shadowOf(shown.contentIntent).isActivity).isTrue()
        assertThat(opened.component?.className).isEqualTo("app.openhikes.MainActivity")
        assertThat(opened.hasCategory(Intent.CATEGORY_LAUNCHER)).isFalse()
        assertThat(opened.extras?.keySet()).containsExactly(RecordingForegroundService.EXTRA_OPEN_RECORDING)
    }

    @Test
    fun aFollowedTrailOpensThatTrailAndIsTakenBackOnItsOwn() {
        notifier.tell(InterruptedHike(HikeInterruption.APP_CLOSED))
        notifier.tell(InterruptedHike(HikeInterruption.APP_CLOSED, walkedHikeId = HikeId("trail-1")))
        assertThat(shown()).hasSize(2)

        notifier.withdrawRecording()

        val walk = shown().single()
        assertThat(walk.text(NotificationCompat.EXTRA_TITLE)).isEqualTo("Following stopped")
        val opened = shadowOf(walk.contentIntent).savedIntent
        assertThat(opened.getStringExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID)).isEqualTo("trail-1")
        assertThat(opened.hasExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING)).isFalse()

        notifier.withdrawWalk()
        assertThat(shown()).isEmpty()
    }

    @Test
    fun everyReasonHasASentenceOfItsOwnAndEachSaysWhatIsKept() {
        val stopped = HikeInterruption.entries - HikeInterruption.NOT_STARTED - HikeInterruption.NOT_TAKEN_OVER
        val sentences = stopped.map { why ->
            notifier.tell(InterruptedHike(why))
            shown().single().text(NotificationCompat.EXTRA_BIG_TEXT).also {
                // Only a hike that was stopped is on disk to its last point.
                val kept = if (why == HikeInterruption.NOT_SAVED) "Everything so far" else "What was already saved"
                assertWithMessage("$why").that(it).endsWith("$kept is kept.")
            }
        }
        assertThat(sentences.toSet()).hasSize(stopped.size)
    }

    @Test
    fun aRecordingThatNeverBeganIsNotSaidToBeKept() {
        notifier.tell(InterruptedHike(HikeInterruption.NOT_STARTED))

        assertThat(shown().single().text(NotificationCompat.EXTRA_TITLE)).isEqualTo("Couldn’t start hike")
        assertThat(shown().single().text(NotificationCompat.EXTRA_BIG_TEXT))
            .isEqualTo("Your hike hasn’t started. Try starting it again in a moment.")
    }

    @Test
    fun aRecordingThatCouldNotTakeOverIsSaidToWaitPaused() {
        notifier.tell(InterruptedHike(HikeInterruption.NOT_TAKEN_OVER))

        assertThat(shown().single().text(NotificationCompat.EXTRA_TITLE)).isEqualTo("Couldn’t resume hike")
        assertThat(shown().single().text(NotificationCompat.EXTRA_BIG_TEXT))
            .isEqualTo("Your hike is still paused. Try resuming it again in a moment.")
    }

    @Test
    fun itsChannelCanBeTurnedOffOnItsOwnAndMayAlert() {
        assertThat(manager.getNotificationChannel(AndroidInterruptedHikeNotifier.CHANNEL_ID)).isNull()

        notifier.tell(InterruptedHike(HikeInterruption.APP_CLOSED))

        val channel = manager.getNotificationChannel(AndroidInterruptedHikeNotifier.CHANNEL_ID)
        assertThat(channel.importance).isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
        assertThat(channel.description).isNotEmpty()
        assertThat(channel.id).isNotEqualTo(RecordingNotificationBuilder.CHANNEL_ID)
    }

    @Test
    fun withoutTheHikersLeaveNothingIsPostedAndNothingBreaks() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        notifier.tell(InterruptedHike(HikeInterruption.APP_CLOSED))
        notifier.withdrawRecording()

        assertThat(shown()).isEmpty()
    }

    private fun shown(): List<Notification> = shadowOf(manager).allNotifications

    private fun Notification.text(key: String): String = extras.getCharSequence(key).toString()
}
