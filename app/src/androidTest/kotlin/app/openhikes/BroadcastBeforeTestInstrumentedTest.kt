package app.openhikes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test

/**
 * Broadcasts to the app's receivers while there is no Hilt component, as Android's own come to a
 * test's process that is still starting: after a boot, an update, or a change of time or language.
 *
 * The test has no `HiltAndroidRule` on purpose. Every instrumented test is in that state until its
 * rule runs, and this one stays in it. Without `OpenHikesTestRunner`'s part the first broadcast ends
 * the process.
 */
class BroadcastBeforeTestInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aBroadcastThatFindsNoHiltComponentLeavesTheTestRunning() {
        val receivers = receiversOfTheApp()
        assertThat(receivers).isNotEmpty()

        receivers.forEach { receiver ->
            assertWithMessage("$receiver was done with its broadcast").that(isDeliveredTo(receiver)).isTrue()
        }
    }

    private fun receiversOfTheApp(): List<String> {
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_RECEIVERS.toLong())
        return context.packageManager.getPackageInfo(context.packageName, flags).receivers.orEmpty()
            .map { it.name }
            .filter { it.startsWith("app.openhikes.") }
    }

    /** An ordered broadcast tells its sender when the receiver is done, whether it threw or not. */
    private fun isDeliveredTo(receiver: String): Boolean {
        val done = CountDownLatch(1)
        val whenDone = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = done.countDown()
        }
        val intent = Intent().setClassName(context, receiver).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        context.sendOrderedBroadcast(intent, null, whenDone, null, 0, null, null)
        return done.await(DEVICE_WAIT_MILLIS, TimeUnit.MILLISECONDS)
    }
}
