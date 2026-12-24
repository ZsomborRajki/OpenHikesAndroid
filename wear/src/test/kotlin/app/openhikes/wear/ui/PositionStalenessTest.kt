package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.foundation.LocalAmbientModeManager
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WatchFollowPosition
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * When a screen learns that no fix has come for too long: by its own wait with the wrist up, at the
 * ambient tick with it down, and before it draws again after the watch slept, when no wait ran.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class PositionStalenessTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val ambientModeManager = FakeAmbientModeManager()
    private val screen = Screen()
    private val position = mutableStateOf<WatchFollowPosition?>(null)

    /** What a screen was drawn with, one for each time it was composed. */
    private val drawn = mutableListOf<Boolean>()
    private var clockReads = 0

    /** How far the watch's clock is ahead of the waits that run on it: the time it has slept. */
    private var sleptMillis = 0L

    private class Screen : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    private fun elapsedRealtimeMillis(): Long = STARTED + composeRule.mainClock.currentTime + sleptMillis

    private fun fix() {
        position.value = WatchFollowPosition(
            coordinate = GeoCoordinate(46.0, 8.0),
            courseDegrees = null,
            fixEpochMillis = 0L,
            takenAtMillis = elapsedRealtimeMillis(),
            nearestOnTrail = GeoCoordinate(46.0, 8.0),
            offTrailMeters = 0.0
        )
    }

    private fun show() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalAmbientModeManager provides ambientModeManager,
                LocalLifecycleOwner provides screen
            ) {
                val isStale = isPositionStale(position) {
                    clockReads += 1
                    elapsedRealtimeMillis()
                }.value
                SideEffect { drawn += isStale }
            }
        }
        composeRule.waitForIdle()
    }

    private fun pass(millis: Long) {
        composeRule.mainClock.advanceTimeBy(millis)
        composeRule.waitForIdle()
    }

    @Test
    fun withTheWristUpTheScreenIsDrawnOnceForTheLossAndOnceForTheNextFix() {
        fix()
        show()
        // A walk's worth of fixes redraws nothing.
        repeat(12) {
            pass(5_000)
            fix()
        }
        pass(29_000)
        assertThat(drawn).containsExactly(false)

        pass(2_000)
        assertThat(drawn).containsExactly(false, true).inOrder()

        // Lost, nothing waits any more, however long it takes.
        clockReads = 0
        pass(600_000)
        assertThat(clockReads).isEqualTo(0)

        fix()
        pass(100)
        assertThat(drawn).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun beforeTheFirstFixNothingIsLostAndNothingWaits() {
        show()
        clockReads = 0

        pass(60_000)

        assertThat(drawn).containsExactly(false)
        assertThat(clockReads).isEqualTo(0)
    }

    @Test
    fun aScreenOpenedOnAnOldPositionIsRightFromTheStart() {
        fix()
        sleptMillis = 60_000L

        show()

        assertThat(drawn).containsExactly(true)
    }

    @Test
    fun withTheWristDownTheClockIsReadAtTheAmbientTickAlone() {
        fix()
        show()
        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(1)

        clockReads = 0
        pass(45_000)
        assertThat(clockReads).isEqualTo(0)
        assertThat(drawn).doesNotContain(true)

        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(1)
        assertThat(drawn.last()).isTrue()
    }

    /** The watch slept through the wait: the first thing drawn as the wrist comes up is right already. */
    @Test
    fun theWristComingUpAfterTheWatchSleptShowsTheLossAtOnce() {
        fix()
        show()
        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        drawn.clear()

        sleptMillis = 600_000L
        ambientModeManager.enterInteractive()
        composeRule.waitForIdle()

        assertThat(drawn.first()).isTrue()
        assertThat(drawn).doesNotContain(false)
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(0)
    }

    @Test
    fun withTheScreenOffNothingWaitsAndItsReturnReadsTheClockAgain() {
        fix()
        show()
        drawn.clear()
        composeRule.runOnUiThread { screen.lifecycle.currentState = Lifecycle.State.CREATED }

        clockReads = 0
        pass(45_000)
        assertThat(clockReads).isEqualTo(0)
        assertThat(drawn).isEmpty()

        composeRule.runOnUiThread { screen.lifecycle.currentState = Lifecycle.State.RESUMED }
        assertThat(clockReads).isAtLeast(1)
        composeRule.waitForIdle()
        assertThat(drawn).containsExactly(true)
    }

    private companion object {
        const val STARTED = 5_000_000L
    }
}
