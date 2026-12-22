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
     * for a time change, which only Android may send.
     */
    @Test
    fun aTimeChangeBeforeAnInstrumentedTestHasItsComponentIsDropped() {
        val receiver = TrailStatsWidgetReceiver()
        val failure = assertThrows(IllegalStateException::class.java) {
            receiver.onReceive(
                ApplicationProvider.getApplicationContext<Context>(),
                Intent(Intent.ACTION_TIME_CHANGED)
            )
        }

        assertThat(OpenHikesTestRunner().onException(receiver, failure)).isTrue()
    }
}
