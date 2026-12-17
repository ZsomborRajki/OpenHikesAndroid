package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapBasemapCoordinatorTest {
    @Test
    fun aConnectionThatComesAndGoesNeverCountsAsBackUntilItHolds() = runTest {
        val allowed = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            allowed.holdingReturn(HOLD).collect { seen += it }
        }
        assertThat(seen).containsExactly(false)

        // Signal for a few seconds at a time, then gone again: the map stays on the download.
        repeat(3) {
            allowed.value = true
            advanceTimeBy(HOLD - 1)
            runCurrent()
            allowed.value = false
            runCurrent()
        }
        assertThat(seen).containsExactly(false)

        allowed.value = true
        advanceTimeBy(HOLD + 1)
        runCurrent()
        assertThat(seen).containsExactly(false, true).inOrder()

        // Losing it counts at once.
        allowed.value = false
        runCurrent()
        assertThat(seen).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun aLaunchWithAConnectionIsNotHeldBack() = runTest {
        val seen = MutableStateFlow(true).holdingReturn(HOLD).let { flow ->
            val values = mutableListOf<Boolean>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect { values += it } }
            values
        }
        assertThat(seen).containsExactly(true)
    }

    private companion object {
        const val HOLD = MapBasemapCoordinator.RETURN_HOLD_MILLIS
    }
}
