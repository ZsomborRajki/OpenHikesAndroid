package app.openhikes.core.common

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What a switch saved through [ControlSaves] shows while its change is written and the store
 * reports it, in either order: never a value older than the one the hiker asked for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ControlSavesTest {
    private enum class Control { FOLLOW, PINS }

    private val write = CompletableDeferred<ControlSaveOutcome>()

    @Test
    fun retryAndDismissIgnoreANewerFailureOfTheSameSwitch() = runTest {
        val saves = ControlSaves(this, controls = setOf(Control.PINS))
        var attempts = 0
        saves.save(Control.PINS, false) {
            attempts++
            ControlSaveOutcome.FAILED
        }
        runCurrent()
        val first = saves.failedRequests.first().getValue(Control.PINS)
        saves.retryFailure(Control.PINS, first)
        runCurrent()
        val second = saves.failedRequests.first().getValue(Control.PINS)
        assertThat(second).isNotEqualTo(first)

        saves.retryFailure(Control.PINS, first)
        runCurrent()
        saves.dismissFailure(Control.PINS, first)
        assertThat(attempts).isEqualTo(2)
        assertThat(saves.failedRequests.first()).containsExactly(Control.PINS, second)

        saves.dismissFailure(Control.PINS, second)
        assertThat(saves.failedRequests.first()).isEmpty()
    }

    @Test
    fun aRetryUsesTheWriterCapturedByTheOriginalTap() = runTest {
        val targets = mutableListOf<Int>()
        val saves = ControlSaves(this, controls = setOf(Control.FOLLOW))
        fun tap(target: Int) {
            saves.save(Control.FOLLOW, false) {
                targets += target
                ControlSaveOutcome.FAILED
            }
        }
        tap(1)
        runCurrent()
        saves.retryFailed()
        runCurrent()
        tap(2)
        runCurrent()
        assertThat(targets).containsExactly(1, 1, 2).inOrder()
    }

    @Test
    fun theSwitchHoldsTheAskedForValueWhenTheStoreReportsItBeforeTheWriteReturns() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        saves.onStored(Control.FOLLOW, false)

        saves.save(Control.FOLLOW, true)
        advanceUntilIdle()
        saves.onStored(Control.FOLLOW, true)
        write.complete(ControlSaveOutcome.SAVED)
        advanceUntilIdle()

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true).inOrder()
        assertThat(saves.shownValue(Control.FOLLOW, unreported = false)).isTrue()
    }

    @Test
    fun theSwitchHoldsTheAskedForValueWhenTheWriteReturnsBeforeTheStoreReportsIt() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        saves.onStored(Control.FOLLOW, false)

        saves.save(Control.FOLLOW, true)
        assertThat(saves.storedValue(Control.FOLLOW).first()).isFalse()
        write.complete(ControlSaveOutcome.SAVED)
        advanceUntilIdle()
        assertThat(saves.storedValue(Control.FOLLOW).first()).isTrue()
        saves.onStored(Control.FOLLOW, true)

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true).inOrder()
    }

    @Test
    fun aSwitchSettledWhenItsWriteReturnedShowsAValueStoredLaterFromElsewhere() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        saves.onStored(Control.FOLLOW, false)
        saves.save(Control.FOLLOW, true)
        advanceUntilIdle()
        saves.onStored(Control.FOLLOW, true)
        write.complete(ControlSaveOutcome.SAVED)
        advanceUntilIdle()

        // Changed elsewhere once the save is done: the asked-for value no longer shows.
        saves.onStored(Control.FOLLOW, false)

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true, false).inOrder()
        assertThat(saves.shownValue(Control.FOLLOW, unreported = true)).isFalse()
    }

    @Test
    fun aSwitchSettledWhenTheStoreCaughtUpShowsAValueStoredLaterFromElsewhere() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        saves.onStored(Control.FOLLOW, false)
        saves.save(Control.FOLLOW, true)
        write.complete(ControlSaveOutcome.SAVED)
        advanceUntilIdle()
        saves.onStored(Control.FOLLOW, true)

        // Changed elsewhere once the save is done: the asked-for value no longer shows.
        saves.onStored(Control.FOLLOW, false)

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true, false).inOrder()
        assertThat(saves.shownValue(Control.FOLLOW, unreported = true)).isFalse()
    }

    @Test
    fun anOldReadThatArrivesAfterTheSaveButBeforeCancellationNeverShows() = runTest {
        val saves = ControlSaves(
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
            writers = mapOf<Control, suspend (Boolean) -> ControlSaveOutcome>(
                Control.FOLLOW to { ControlSaveOutcome.SAVED }
            )
        )
        val shown = recordShown(saves)
        var reads = 0
        val values = flow {
            reads += 1
            emit(true)
            if (reads == 1) {
                // The writer finishes inline. This old read delivers Off before it yields to the
                // coroutine that cancels it and starts the next read.
                saves.save(Control.FOLLOW, true)
                emit(false)
            }
        }

        backgroundScope.launch { saves.observeStored(Control.FOLLOW, values) }
        runCurrent()

        assertThat(reads).isEqualTo(2)
        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(true)
    }

    @Test
    fun aFailedUndoFallsBackToTheOvertakenSaveBeforeItsFreshReadArrives() = runTest {
        val readBack = CompletableDeferred<Boolean>()
        val undo = CompletableDeferred<ControlSaveOutcome>()
        val saves = ControlSaves(
            scope = backgroundScope,
            writers = mapOf<Control, suspend (Boolean) -> ControlSaveOutcome>(
                Control.FOLLOW to { enabled -> if (enabled) write.await() else undo.await() }
            )
        )
        var reads = 0
        val values = flow { emit(if (++reads == 1) false else readBack.await()) }
        backgroundScope.launch { saves.observeStored(Control.FOLLOW, values) }
        runCurrent()
        saves.save(Control.FOLLOW, true)
        runCurrent()
        saves.save(Control.FOLLOW, false)
        write.complete(ControlSaveOutcome.SAVED)
        runCurrent()
        assertThat(reads).isEqualTo(2)
        assertThat(saves.storedValue(Control.FOLLOW).first()).isTrue()
        assertThat(saves.shownValues.first()).containsEntry(Control.FOLLOW, false)

        undo.complete(ControlSaveOutcome.FAILED)
        runCurrent()
        assertThat(saves.shownValues.first()).containsEntry(Control.FOLLOW, true)
        assertThat(saves.failedControls.first()).containsExactly(Control.FOLLOW)
        readBack.complete(true)
        runCurrent()
        assertThat(saves.storedValue(Control.FOLLOW).first()).isTrue()
    }

    @Test
    fun aFreshReadCanAlreadyHoldAnotherScreensChangeWhenTheWriterFinishes() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        // Another screen restores Off before the first screen can read back its On.
        backgroundScope.launch { saves.observeStored(Control.FOLLOW, flowOf(false)) }
        runCurrent()
        saves.save(Control.FOLLOW, true)
        runCurrent()
        write.complete(ControlSaveOutcome.SAVED)
        runCurrent()

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun aReportOfTheOldValueWhileTheWriteRunsLeavesTheSwitchOnTheAskedForValue() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        saves.onStored(Control.FOLLOW, false)

        saves.save(Control.FOLLOW, true)
        advanceUntilIdle()
        saves.onStored(Control.FOLLOW, false)

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true).inOrder()
    }

    @Test
    fun aFailedWriteGoesBackToWhatIsStoredAndIsKeptToTryAgain() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        saves.onStored(Control.FOLLOW, false)

        saves.save(Control.FOLLOW, true)
        write.complete(ControlSaveOutcome.FAILED)
        advanceUntilIdle()

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true, false).inOrder()
        assertThat(saves.failedControls.first()).containsExactly(Control.FOLLOW)
    }

    @Test
    fun aCancelledWriteGoesBackToWhatIsStoredWithoutAFailure() = runTest {
        val saves = controlSaves()
        val shown = recordShown(saves)
        saves.onStored(Control.FOLLOW, false)

        saves.save(Control.FOLLOW, true)
        advanceUntilIdle()
        write.completeExceptionally(CancellationException("write cancelled"))
        advanceUntilIdle()

        assertThat(shown.map { it[Control.FOLLOW] }).containsExactly(false, true, false).inOrder()
        assertThat(saves.failedControls.first()).isEmpty()
    }

    @Test
    fun dismissingTheFailureOfAnotherValueKeepsIt() = runTest {
        val saves = controlSaves()
        saves.onStored(Control.FOLLOW, false)
        saves.save(Control.FOLLOW, true)
        write.complete(ControlSaveOutcome.FAILED)
        advanceUntilIdle()

        saves.dismissFailure(Control.FOLLOW, enabled = false)
        assertThat(saves.failedControls.first()).containsExactly(Control.FOLLOW)

        saves.dismissFailure(Control.FOLLOW, enabled = true)
        assertThat(saves.failedControls.first()).isEmpty()
    }

    @Test
    fun aControlNeitherAskedForNorReportedIsLeftToWhatTheScreenReads() = runTest {
        val saves = controlSaves()
        saves.onStored(Control.FOLLOW, false)

        assertThat(saves.shownValues.first()).doesNotContainKey(Control.PINS)
        assertThat(saves.shownValue(Control.PINS, unreported = true)).isTrue()

        saves.save(Control.PINS, false)
        assertThat(saves.shownValues.first()).containsEntry(Control.PINS, false)
        assertThat(saves.shownValue(Control.PINS, unreported = true)).isFalse()
    }

    /** Saves whose writes run when the test advances, as foreground work it waits for. */
    private fun TestScope.controlSaves() = ControlSaves(
        scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        writers = mapOf<Control, suspend (Boolean) -> ControlSaveOutcome>(
            Control.FOLLOW to { _ -> write.await() },
            Control.PINS to { _ -> CompletableDeferred<ControlSaveOutcome>().await() }
        )
    )

    /** Every value [ControlSaves.shownValues] publishes, heard as it is published. */
    private fun TestScope.recordShown(saves: ControlSaves<Control>): List<Map<Control, Boolean>> {
        val shown = mutableListOf<Map<Control, Boolean>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            saves.shownValues.collect { values -> if (values.isNotEmpty()) shown += values }
        }
        return shown
    }
}
