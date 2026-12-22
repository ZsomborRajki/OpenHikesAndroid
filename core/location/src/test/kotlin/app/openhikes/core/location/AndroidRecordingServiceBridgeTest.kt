package app.openhikes.core.location

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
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
        val delivered = checkNotNull(shadowApp.nextStartedService)
        assertThat(start.isCompleted).isFalse()

        bridge.stopService()

        assertThat(shadowApp.nextStoppedService).isNull()
        assertThat(promote(delivered)).isTrue()
        start.await()
        bridge.stopService()
        assertThat(shadowApp.nextStoppedService).isNotNull()
    }

    @Test
    fun aNewerStartWithdrawsAHeldStop() = runTest {
        val first = askForService()
        bridge.stopService()
        val second = askForService()

        assertThat(promote(shadowApp.nextStartedService)).isFalse()
        assertThat(second.isCompleted).isFalse()
        assertThat(promote(shadowApp.nextStartedService)).isFalse()
        assertThat(shadowApp.nextStoppedService).isNull()
        first.await()
        second.await()
    }

    @Test
    fun aRefusedPromotionIsThrownToTheStartItAnswersAndLeavesTheNextOneItsOwnAnswer() = runTest {
        val first = askForService()
        val second = askForService()
        val refusal = SecurityException("Starting FGS with type location requires permissions")

        refuse(shadowApp.nextStartedService, refusal)

        assertThat(first.await()).isEqualTo(refusal)
        assertThat(second.isCompleted).isFalse()
        // Android may allow the second, made from the screen, what it refused the first.
        promote(shadowApp.nextStartedService)
        assertThat(second.await()).isNull()
        assertThat(gate.stopNowOrWhenPromoted()).isTrue()
    }

    @Test
    fun aStopHeldWhileOneStartIsRefusedWaitsForTheOneStillPending() = runTest {
        val first = askForService()
        val second = askForService()
        bridge.stopService()

        refuse(shadowApp.nextStartedService, SecurityException("Starting FGS with type location requires permissions"))
        assertThat(shadowApp.nextStoppedService).isNull()

        assertThat(promote(shadowApp.nextStartedService)).isTrue()
        assertThat(first.await()).isInstanceOf(SecurityException::class.java)
        assertThat(second.await()).isNull()
    }

    @Test
    fun aStopHeldForARefusedStartIsNotDueOnTheNextOne() = runTest {
        val refused = askForService()
        bridge.stopService()

        refuse(shadowApp.nextStartedService, SecurityException("Starting FGS with type location requires permissions"))
        refused.await()
        // Nothing waits any more, so a stop is not held for a promotion that never comes.
        assertThat(gate.stopNowOrWhenPromoted()).isTrue()

        val next = askForService()
        assertThat(promote(shadowApp.nextStartedService)).isFalse()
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
        promote(shadowApp.nextStartedService)
        assertThat(earlier.await()).isNull()
    }

    @Test
    fun aStopHeldForAStartAndroidThenTurnsDownIsCarriedOut() = runTest {
        val turningDown = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): ComponentName {
                bridge.stopService()
                assertThat(shadowApp.nextStoppedService).isNull()
                error("Background start not allowed")
            }
        }

        val refusal = askForService(AndroidRecordingServiceBridge(turningDown, gate)).await()

        assertThat(refusal).isInstanceOf(IllegalStateException::class.java)
        // The service another start brought up would otherwise outlive the stop.
        assertThat(shadowApp.nextStoppedService).isNotNull()
    }

    @Test
    fun aStartWithoutAnIdOrWithOneAlreadyAnsweredAnswersNobody() = runTest {
        val refusal = SecurityException("Starting FGS with type location requires permissions")
        val first = askForService()
        val delivered = checkNotNull(shadowApp.nextStartedService)
        promote(delivered)
        assertThat(first.await()).isNull()
        val waiting = askForService()

        refuse(delivered, refusal)
        promote(delivered)
        refuse(Intent(RecordingForegroundService.ACTION_START), refusal)
        promote(Intent(RecordingForegroundService.ACTION_START))

        assertThat(waiting.isCompleted).isFalse()
        promote(shadowApp.nextStartedService)
        assertThat(waiting.await()).isNull()
    }

    /**
     * Two threads: the recording is noted down first, but the trail's start reaches Android before
     * it. The trail asks in the background scope, so that one left waiting fails the test here
     * rather than holding it up for good: the wait cannot be cancelled.
     */
    @Test
    fun aRefusalReachesTheStartItBelongsToThoughAnotherWasNotedDownBeforeIt() = runTest {
        val refusal = SecurityException("Starting FGS with type location requires permissions")
        val notAllowed = IllegalStateException("Background start not allowed")
        lateinit var trail: Deferred<RuntimeException?>
        val overtaken = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): ComponentName {
                trail = backgroundScope.askForService()
                refuse(shadowApp.nextStartedService, refusal)
                throw notAllowed
            }
        }

        val recording = backgroundScope.askForService(AndroidRecordingServiceBridge(overtaken, gate))
        runCurrent()

        assertThat(recording.getCompleted()).isEqualTo(notAllowed)
        assertThat(trail.isCompleted).isTrue()
        assertThat(trail.getCompleted()).isEqualTo(refusal)
        assertThat(gate.stopNowOrWhenPromoted()).isTrue()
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
        refuse(shadowApp.nextStartedService, refusal)
        left.join()

        assertThat(heard).isEqualTo(refusal)
    }

    /** The service answers the start that [intent] delivers to it with [refusal]. */
    private fun refuse(intent: Intent, refusal: RuntimeException) = gate.refused(requestIdOf(intent), refusal)

    /** The service went to the foreground for the start that [intent] delivers; returns whether a stop is due. */
    private fun promote(intent: Intent): Boolean = gate.promoted(requestIdOf(intent))

    private fun requestIdOf(intent: Intent): String? =
        intent.getStringExtra(RecordingForegroundService.EXTRA_START_REQUEST_ID)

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
