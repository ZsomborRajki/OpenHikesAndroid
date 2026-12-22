package app.openhikes.wear.complication

import android.app.AlarmManager
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class AlarmElapsedTimerTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))

    /** One that does not wake it is held back while the screen is off, for up to an hour. */
    @Test
    fun itWaitsForAnAlarmThatWakesTheWatch() = runTest {
        val due = SystemClock.elapsedRealtime() + 60_000L
        val waiting = launch { AlarmElapsedTimer(context).wait(60_000L) }
        runCurrent()

        val alarm = alarms.scheduledAlarms.single()
        assertThat(alarm.getType()).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
        assertThat(alarm.triggerAtMs).isEqualTo(due)
        assertThat(waiting.isCompleted).isFalse()

        alarms.fireAlarm(alarm)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertThat(waiting.isCompleted).isTrue()
    }

    @Test
    fun aWaitNoLongerNeededLeavesNoAlarm() = runTest {
        val waiting = launch { AlarmElapsedTimer(context).wait(60_000L) }
        runCurrent()

        waiting.cancel()
        runCurrent()

        assertThat(alarms.scheduledAlarms).isEmpty()
    }
}
