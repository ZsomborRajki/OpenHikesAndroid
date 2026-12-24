package app.openhikes.core.location

import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidAutoPauseReminderAlarmTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val pause = RecordingAutoPause("rec-1", stoppedAtEpochMillis = 1_700_000_000_000L)

    @Test
    fun theAlarmWakesASleepingPhoneByTheClockNoOneCanChange() {
        AndroidAutoPauseReminderAlarm(context).schedule(pause, atElapsedMillis = 1_800_000L)

        val alarm = alarms().single()
        assertThat(alarm.getType()).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
        assertThat(alarm.triggerAtMs).isEqualTo(1_800_000L)
        assertThat(alarm.isAllowWhileIdle).isTrue()
        // Inexact, which needs no permission of its own.
        assertThat(alarm.windowLengthMs).isNotEqualTo(ShadowAlarmManager.WINDOW_EXACT)
    }

    @Test
    fun onlyTheAppsOwnReceiverIsReached() {
        AndroidAutoPauseReminderAlarm(context).schedule(pause, atElapsedMillis = 1_800_000L)

        @Suppress("DEPRECATION") // Robolectric has no other way to what an alarm sends.
        val sent = shadowOf(alarms().single().operation)
        assertThat(sent.isBroadcast).isTrue()
        assertThat(sent.isImmutable).isTrue()
        val receiver = context.packageManager.getReceiverInfo(checkNotNull(sent.savedIntent.component), 0)
        assertThat(receiver.name).isEqualTo(AutoPauseReminderReceiver::class.java.name)
        assertThat(receiver.exported).isFalse()
    }

    @Test
    fun aLaterPauseReplacesTheAlarmAndANewProcessCanCancelIt() {
        AndroidAutoPauseReminderAlarm(context).schedule(pause, atElapsedMillis = 1_800_000L)
        AndroidAutoPauseReminderAlarm(context).schedule(
            RecordingAutoPause("rec-2", stoppedAtEpochMillis = 1_700_000_900_000L),
            atElapsedMillis = 2_700_000L
        )
        assertThat(alarms().single().triggerAtMs).isEqualTo(2_700_000L)

        // One of its own, as a new process has.
        AndroidAutoPauseReminderAlarm(context).cancel()
        assertThat(alarms()).isEmpty()

        AndroidAutoPauseReminderAlarm(context).cancel()
        assertThat(alarms()).isEmpty()
    }

    private fun alarms() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
}
