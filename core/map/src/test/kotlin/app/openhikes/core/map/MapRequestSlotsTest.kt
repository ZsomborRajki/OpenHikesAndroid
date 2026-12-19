package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapRequestSlotsTest {
    private val slots = MapRequestSlots(limit = 1)
    private val started = mutableListOf<String>()

    @Test
    fun aWaitingRegularRequestGoesBeforeEveryLowOneAndEachLevelInTurn() = runTest {
        val first = CompletableDeferred<Unit>()
        launch {
            slots.withSlot(lowPriority = false) {
                started += "first"
                first.await()
            }
        }
        runCurrent()
        for ((name, low) in listOf("low 1" to true, "regular 1" to false, "low 2" to true, "regular 2" to false)) {
            launch { slots.withSlot(lowPriority = low) { started += name } }
            runCurrent()
        }

        first.complete(Unit)
        runCurrent()

        assertThat(started).containsExactly("first", "regular 1", "regular 2", "low 1", "low 2").inOrder()
    }

    @Test
    fun aRequestDroppedWhileItWaitsLeavesNoSlotTakenAndNoTurnLost() = runTest {
        val first = CompletableDeferred<Unit>()
        launch {
            slots.withSlot(lowPriority = false) {
                started += "first"
                first.await()
            }
        }
        runCurrent()
        val dropped = launch { slots.withSlot(lowPriority = false) { started += "dropped" } }
        launch { slots.withSlot(lowPriority = true) { started += "next" } }
        runCurrent()

        dropped.cancel()
        first.complete(Unit)
        runCurrent()
        launch { slots.withSlot(lowPriority = false) { started += "later" } }
        runCurrent()

        assertThat(started).containsExactly("first", "next", "later").inOrder()
    }

    @Test
    fun upToTheLimitRunAtOnce() = runTest {
        val wide = MapRequestSlots(limit = 2)
        val hold = CompletableDeferred<Unit>()
        repeat(3) { index ->
            launch {
                wide.withSlot(lowPriority = false) {
                    started += "$index"
                    hold.await()
                }
            }
        }
        runCurrent()

        assertThat(started).containsExactly("0", "1")

        hold.complete(Unit)
        runCurrent()

        assertThat(started).containsExactly("0", "1", "2")
    }
}
