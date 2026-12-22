package app.openhikes.core.location

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidRecordingServiceBridgeTest {
    private lateinit var app: Application
    private lateinit var shadowApp: ShadowApplication
    private lateinit var gate: RecordingServicePromotionGate
    private lateinit var bridge: AndroidRecordingServiceBridge

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowApp = shadowOf(app)
        gate = RecordingServicePromotionGate()
        bridge = AndroidRecordingServiceBridge(app, gate)
    }

    @Test
    fun stopRefusedBeforePromotionIsHeldUntilTheServicePromotes() = runTest {
        val start = askForService()
        assertThat(shadowApp.nextStartedService).isNotNull()
        assertThat(start.isCompleted).isFalse()

        bridge.stopService()

        assertThat(shadowApp.nextStoppedService).isNull()
        assertThat(gate.promoted()).isTrue()
        start.await()
        bridge.stopService()
        assertThat(shadowApp.nextStoppedService).isNotNull()
    }

    @Test
    fun aNewerStartWithdrawsAHeldStop() = runTest {
        val first = askForService()
        bridge.stopService()
        val second = askForService()

        assertThat(gate.promoted()).isFalse()
        assertThat(shadowApp.nextStoppedService).isNull()
        first.await()
        second.await()
    }

    @Test
    fun aRefusedPromotionIsThrownToTheStartItAnswersAndLeavesTheNextOneItsOwnAnswer() = runTest {
        val first = askForService()
        val second = askForService()
        val refusal = SecurityException("Starting FGS with type location requires permissions")

        gate.refused(refusal)

        assertThat(first.await()).isEqualTo(refusal)
        assertThat(second.isCompleted).isFalse()
        // Android may allow the second, made from the screen, what it refused the first.
        gate.promoted()
        assertThat(second.await()).isNull()
        assertThat(gate.stopNowOrWhenPromoted()).isTrue()
    }

    @Test
    fun aStopHeldWhileOneStartIsRefusedWaitsForTheOneStillPending() = runTest {
        val first = askForService()
        val second = askForService()
        bridge.stopService()

        gate.refused(SecurityException("Starting FGS with type location requires permissions"))
        assertThat(shadowApp.nextStoppedService).isNull()

        assertThat(gate.promoted()).isTrue()
        assertThat(first.await()).isInstanceOf(SecurityException::class.java)
        assertThat(second.await()).isNull()
    }

    @Test
    fun aStopHeldForARefusedStartIsNotDueOnTheNextOne() = runTest {
        val refused = askForService()
        bridge.stopService()

        gate.refused(SecurityException("Starting FGS with type location requires permissions"))
        refused.await()
        // Nothing waits any more, so a stop is not held for a promotion that never comes.
        assertThat(gate.stopNowOrWhenPromoted()).isTrue()

        val next = askForService()
        assertThat(gate.promoted()).isFalse()
        assertThat(next.await()).isNull()
    }

    @Test
    fun aStartAndroidDropsWithoutAWordIsARefusal() = runTest {
        val restricted = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): ComponentName? = null
        }

        val refusal = askForService(AndroidRecordingServiceBridge(restricted, gate)).await()

        assertThat(refusal).isInstanceOf(IllegalStateException::class.java)
        assertThat(gate.stopNowOrWhenPromoted()).isTrue()
    }

    @Test
    fun aRequestRefusedAtOnceLeavesAnEarlierOneWaitingForItsAnswer() = runTest {
        val refusing = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): ComponentName = error("Background start not allowed")
        }
        val earlier = askForService()

        val refusal = askForService(AndroidRecordingServiceBridge(refusing, gate)).await()

        assertThat(refusal).isInstanceOf(IllegalStateException::class.java)
        assertThat(earlier.isCompleted).isFalse()
        gate.promoted()
        assertThat(earlier.await()).isNull()
    }

    @Test
    fun aCallerCancelledMeanwhileStillHearsTheAnswer() = runTest {
        val refusal = SecurityException("Starting FGS with type location requires permissions")
        var heard: Throwable? = null
        val caller = launch {
            try {
                bridge.ensureStarted()
            } catch (refused: SecurityException) {
                heard = refused
            }
        }
        runCurrent()

        val left = launch { caller.cancelAndJoin() }
        runCurrent()
        assertThat(caller.isCompleted).isFalse()
        gate.refused(refusal)
        left.join()

        assertThat(heard).isEqualTo(refusal)
    }

    /** What the start was refused with, or `null` once the service was in the foreground. */
    private fun CoroutineScope.askForService(asked: RecordingServiceBridge = bridge) =
        async(start = CoroutineStart.UNDISPATCHED) {
            try {
                asked.ensureStarted()
                null
            } catch (refused: IllegalStateException) {
                refused
            } catch (refused: SecurityException) {
                refused
            }
        }
}
