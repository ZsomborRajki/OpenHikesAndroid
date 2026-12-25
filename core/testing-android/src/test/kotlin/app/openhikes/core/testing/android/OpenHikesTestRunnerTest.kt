package app.openhikes.core.testing.android

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.BackgroundTrailTrackingRestartReceiver
import app.openhikes.core.location.InterruptedHikeCheckReceiver
import app.openhikes.core.location.RecordingForegroundService
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** No test here has a `HiltAndroidRule`, so Hilt has no component, as before an instrumented test begins. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class OpenHikesTestRunnerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val runner = OpenHikesTestRunner()

    @Test
    fun aBroadcastThatCameBeforeTheTestsComponentIsDropped() {
        listOf(BackgroundTrailTrackingRestartReceiver(), InterruptedHikeCheckReceiver()).forEach { receiver ->
            assertThat(runner.onException(receiver, failureOf(receiver))).isTrue()
            assertThat(runner.droppedReceivers.last()).isEqualTo(receiver.javaClass.name)
        }
    }

    @Test
    fun aReceiverThatFailsForAnyOtherReasonStillEndsTheProcess() {
        val sameWords = failureOf(BackgroundTrailTrackingRestartReceiver()).message.orEmpty()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent): Unit = error(sameWords)
        }

        assertThat(runner.onException(receiver, failureOf(receiver))).isFalse()
    }

    @Test
    fun aMissingComponentStillEndsTheProcessWhenNoReceiverAskedForIt() {
        listOf(Activity(), RecordingForegroundService(), context, runner, null).forEach { asker ->
            val failure = failureOf(BackgroundTrailTrackingRestartReceiver())
            assertWithMessage("$asker").that(runner.onException(asker, failure)).isFalse()
        }
        assertThat(runner.droppedReceivers).isEmpty()
    }

    private fun failureOf(receiver: BroadcastReceiver): IllegalStateException =
        assertThrows(IllegalStateException::class.java) {
            receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        }
}
