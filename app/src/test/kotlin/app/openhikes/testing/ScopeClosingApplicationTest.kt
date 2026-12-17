package app.openhikes.testing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.ApplicationScope
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The application scope of a Hilt test ends when Robolectric terminates the test's application,
 * before it resets the Android environment, so a collector that starts or wakes up late never
 * touches Android after its test is over.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class)
class ScopeClosingApplicationTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    private val application: ScopeClosingApplication = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun terminatingCancelsACollectorThatHasNotStartedYet() {
        val startSignal = CompletableDeferred<Unit>()
        var touchedAndroid = false
        val lateCollector = applicationScope.launch {
            startSignal.await()
            touchedAndroid = true
            ContextCompat.registerReceiver(
                application,
                NoOpReceiver(),
                IntentFilter(LATE_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        application.onTerminate()
        startSignal.complete(Unit)

        assertThat(lateCollector.isCancelled).isTrue()
        assertThat(lateCollector.isCompleted).isTrue()
        assertThat(applicationScope.coroutineContext.job.isCompleted).isTrue()
        assertThat(touchedAndroid).isFalse()
    }

    @Test
    fun terminatingUnregistersARunningCollectorsReceiverBeforeReturning() {
        val receiver = NoOpReceiver()
        val registered = CompletableDeferred<Unit>()
        applicationScope.launch {
            callbackFlow<Unit> {
                ContextCompat.registerReceiver(
                    application,
                    receiver,
                    IntentFilter(RUNNING_ACTION),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                registered.complete(Unit)
                awaitClose { application.unregisterReceiver(receiver) }
            }.collect {}
        }
        runBlocking { withTimeout(WAIT_MILLIS) { registered.await() } }
        assertThat(registeredReceivers()).contains(receiver)

        application.onTerminate()

        assertThat(registeredReceivers()).doesNotContain(receiver)
    }

    @Test
    fun terminatingWaitsForAChildThatFinishesOnTheMainThread() {
        val started = CompletableDeferred<Unit>()
        var cleanedUpOnMain = false
        applicationScope.launch {
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { cleanedUpOnMain = true }
            }
        }
        runBlocking { withTimeout(WAIT_MILLIS) { started.await() } }

        application.onTerminate()

        assertThat(cleanedUpOnMain).isTrue()
    }

    private fun registeredReceivers(): List<BroadcastReceiver> =
        shadowOf(application).registeredReceivers.map { it.broadcastReceiver }

    private class NoOpReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = Unit
    }

    private companion object {
        const val LATE_ACTION = "app.openhikes.test.LATE"
        const val RUNNING_ACTION = "app.openhikes.test.RUNNING"
        const val WAIT_MILLIS = 10_000L
    }
}
