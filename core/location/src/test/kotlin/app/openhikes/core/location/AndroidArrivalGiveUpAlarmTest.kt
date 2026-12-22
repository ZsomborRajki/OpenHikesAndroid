package app.openhikes.core.location

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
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
        val context = ApplicationProvider.getApplicationContext<Context>()

        AndroidArrivalGiveUpAlarm(context).schedule(atElapsedMillis = 900_000L)

        val alarm = Shadows.shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.single()
        assertThat(alarm.getType()).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
        assertThat(alarm.triggerAtMs).isEqualTo(900_000L)
    }
}
