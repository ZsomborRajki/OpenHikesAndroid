package app.openhikes.core.location

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidArrivalGiveUpAlarmTest {
    @Test
    fun theAlarmRingsOnElapsedRealtimeWhichNoChangeOfTheClockMoves() {
        val device = TestClock()
        val clock = HikeClock(device).apply { hold(HikeClockUse.SETTING_OFF) }
        val dueAt = clock.nowEpochMillis() + 900_000L
        val dueElapsed = device.monotonicMillis() + 900_000L
        device.set(device.now().minus(Duration.ofHours(1)))
        val context = ApplicationProvider.getApplicationContext<Context>()

        AndroidArrivalGiveUpAlarm(context, clock).schedule(dueAt)

        val alarm = Shadows.shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.single()
        assertThat(alarm.getType()).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
        assertThat(alarm.triggerAtMs).isEqualTo(dueElapsed)
    }
}
