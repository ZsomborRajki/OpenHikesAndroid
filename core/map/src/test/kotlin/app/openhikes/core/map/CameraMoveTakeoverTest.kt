package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CameraMoveTakeoverTest {
    @Test
    fun aMoveAHandInterruptsIsOver() = runTest {
        var isOver = false

        launch {
            // MapLibre cancels the move's own scope, and with that only the call.
            moveUnlessTakenOver { coroutineScope { cancel(CancellationException("A newer input owns the camera")) } }
            isOver = true
        }
        runCurrent()

        assertThat(isOver).isTrue()
    }

    @Test
    fun aMoveWhoseMapIsGoneIsNotOver() = runTest {
        var isOver = false

        val shownMap = launch {
            moveUnlessTakenOver { awaitCancellation() }
            isOver = true
        }
        runCurrent()
        shownMap.cancel()
        runCurrent()

        assertThat(isOver).isFalse()
    }
}
