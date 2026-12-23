package app.openhikes.core.location

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A failed *Record Instead* can be tried again on the screen that asked for it and on no other,
 * whichever of the start and the closing of its screen the recorder comes to first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingSeedRetryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun aStartTheRecorderReachesOnlyAfterItsScreenClosedKeepsNothingForALaterVisit() = runTest {
        val dispatcher = HoldingDispatcher(StandardTestDispatcher(testScheduler))
        val engine = launchEngine(dispatcher)
        engine.hikeRepository.failingDraftClaims = 1

        dispatcher.isHolding = true
        val screen = launch { engine.controller.start(carrying = walkSeed()) }
        runCurrent()
        dispatcher.isHolding = false
        screen.cancel()
        engine.controller.letGoOfUnclaimedWalk()
        runCurrent()

        dispatcher.release()
        runCurrent()

        assertThat(engine.controller.state.value.failure).isInstanceOf(RecordingFailure.Save::class.java)
        assertThat(engine.controller.unclaimedSeed).isNull()
        engine.end()
    }

    @Test
    fun aScreenClosedEarlierTakesNoRetryFromTheOneOpenNow() = runTest {
        val dispatcher = HoldingDispatcher(StandardTestDispatcher(testScheduler))
        val engine = launchEngine(dispatcher)
        dispatcher.isHolding = true
        engine.controller.letGoOfUnclaimedWalk()
        dispatcher.isHolding = false

        val seed = walkSeed()
        engine.hikeRepository.failingDraftClaims = 1
        engine.controller.start(carrying = seed)
        dispatcher.release()
        runCurrent()

        assertThat(engine.controller.unclaimedSeed).isEqualTo(seed)
        engine.end()
    }

    private fun walkSeed(): RecordingSeed {
        val startedAt = clock.now().toEpochMilli() - 1_800_000L
        return RecordingSeed(
            startedAtEpochMillis = startedAt,
            points = listOf(pointAt(47.7184, startedAt), pointAt(47.7190, startedAt + 60_000L))
        )
    }

    private fun pointAt(latitude: Double, atEpochMillis: Long) = RecordingPoint(
        latitude = latitude,
        longitude = 12.8317,
        timestampEpochMillis = atEpochMillis,
        horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS
    )

    private fun TestScope.launchEngine(dispatcher: CoroutineDispatcher): RecordingEngineLaunch {
        val engine = launchRecordingEngine(
            dispatcher = dispatcher,
            journalDir = tempFolder.newFolder(),
            libraryStorage = LibraryStorage.Durable,
            clock = clock
        )
        runCurrent()
        return engine
    }

    /** Puts off what is dispatched while [isHolding], as a busy phone may, until [release]. */
    private class HoldingDispatcher(private val dispatcher: CoroutineDispatcher) : CoroutineDispatcher() {
        var isHolding = false
        private val held = ArrayList<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (isHolding) held += context to block else dispatcher.dispatch(context, block)
        }

        fun release() {
            held.forEach { (context, block) -> dispatcher.dispatch(context, block) }
            held.clear()
        }
    }
}
