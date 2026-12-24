package app.openhikes.core.location

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.Application
import android.app.ApplicationExitInfo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidEndedProcessesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val endedProcesses = AndroidEndedProcesses(context)

    @Test
    fun onlyAnOutingTheHikerStoppedCountsAndTheLastOneDecides() {
        assertThat(endedProcesses.didHikerStopTheApp()).isFalse()

        ended(ApplicationExitInfo.REASON_LOW_MEMORY, IMPORTANCE_FOREGROUND_SERVICE)
        assertThat(endedProcesses.didHikerStopTheApp()).isFalse()

        ended(ApplicationExitInfo.REASON_USER_REQUESTED, IMPORTANCE_FOREGROUND_SERVICE)
        assertThat(endedProcesses.didHikerStopTheApp()).isTrue()

        ended(ApplicationExitInfo.REASON_SIGNALED, IMPORTANCE_FOREGROUND_SERVICE)
        assertThat(endedProcesses.didHikerStopTheApp()).isFalse()
    }

    /** Android begins processes for widgets and broadcasts, and ends those for a swipe or for memory. */
    @Test
    fun aProcessInTheBackgroundSinceSaysNothingOfTheOuting() {
        ended(ApplicationExitInfo.REASON_LOW_MEMORY, IMPORTANCE_FOREGROUND_SERVICE)
        ended(ApplicationExitInfo.REASON_USER_REQUESTED, IMPORTANCE_CACHED)
        assertThat(endedProcesses.didHikerStopTheApp()).isFalse()

        ended(ApplicationExitInfo.REASON_USER_REQUESTED, IMPORTANCE_FOREGROUND_SERVICE)
        ended(ApplicationExitInfo.REASON_LOW_MEMORY, IMPORTANCE_CACHED)
        assertThat(endedProcesses.didHikerStopTheApp()).isTrue()
    }

    private fun ended(reason: Int, importance: Int) {
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.packageName)
                .setReason(reason)
                .setImportance(importance)
                .build()
        )
    }
}
