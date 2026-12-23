package app.openhikes.widget

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.android.OpenHikesTestRunner
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** No test here has a `HiltAndroidRule`, so Hilt has no component, as before an instrumented test begins. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = HiltTestApplication::class)
class TrailStatsWidgetReceiverTest {
    /**
     * This receiver asks Hilt itself, where the app's other receivers have theirs injected, and only
     * for a new time or time zone, which only Android may send.
     */
    @Test
    fun aTimeChangeBeforeAnInstrumentedTestHasItsComponentIsDropped() {
        for (action in listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) {
            val receiver = TrailStatsWidgetReceiver()
            val failure = assertThrows(action, IllegalStateException::class.java) {
                receiver.onReceive(ApplicationProvider.getApplicationContext<Context>(), Intent(action))
            }

            assertThat(OpenHikesTestRunner().onException(receiver, failure)).isTrue()
        }
    }
}
