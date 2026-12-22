package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientModeManager
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.TimeSource
import androidx.wear.compose.material3.TimeText
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchWalkClock
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class RecordingClockTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val ambientModeManager = FakeAmbientModeManager()

    @Test
    fun watchClockSuspendsSecondsInAmbientAndReturnsToAnchorWithoutReplayingTicks() {
        var nowEpochMillis = WatchRecordingFixtures.START_MILLIS
        var clockReads = 0
        composeRule.setContent {
            WatchHost {
                WatchRecordingScreen(
                    state = WatchRecordingFixtures.active(isPaused = false),
                    waiting = WaitingWalks(isLoaded = true),
                    needsPermission = false,
                    actions = WatchRecordingActions(),
                    nowEpochMillis = {
                        clockReads += 1
                        nowEpochMillis
                    },
                    zone = ZoneOffset.UTC
                )
            }
        }

        composeRule.onNodeWithText("On this watch").assertIsDisplayed()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12:34", spoken = "Time hiking 12:34")

        nowEpochMillis += ONE_SECOND_MILLIS
        composeRule.mainClock.advanceTimeBy(ONE_SECOND_MILLIS)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12:35", spoken = "Time hiking 12:35")

        // Entering ambient drops seconds, keeps status and time of day, and subscribes to ambient ticks.
        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("On this watch").assertIsDisplayed()
        composeRule.onNodeWithTag(TIME_TEXT_TAG).assertIsDisplayed()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(CLOCK_AND_FIGURES)

        // Second-level UI ticking is suspended while in ambient.
        clockReads = 0
        nowEpochMillis += THIRTY_SECONDS_MILLIS
        composeRule.mainClock.advanceTimeBy(THIRTY_SECONDS_MILLIS)
        assertThat(clockReads).isEqualTo(0)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        // An ambient tick refreshes the minute reading from the anchor.
        nowEpochMillis += THIRTY_SECONDS_MILLIS
        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "13\u00A0min", spoken = "Time hiking 13 minutes")

        // Returning to interactive draws the current time immediately without replaying missed ticks.
        nowEpochMillis += TWO_MINUTES_FIFTEEN_SECONDS_MILLIS
        clockReads = 0
        ambientModeManager.enterInteractive()
        composeRule.waitForIdle()
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(0)
        assertThat(clockReads).isEqualTo(1)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "15:50", spoken = "Time hiking 15:50")

        nowEpochMillis += ONE_SECOND_MILLIS
        composeRule.mainClock.advanceTimeBy(ONE_SECOND_MILLIS)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "15:51", spoken = "Time hiking 15:51")
    }

    @Test
    fun watchClockPausedKeepsStatusDistinctionAndNeverTicks() {
        var nowEpochMillis = WatchRecordingFixtures.START_MILLIS
        composeRule.setContent {
            WatchHost {
                WatchRecordingScreen(
                    state = WatchRecordingFixtures.active(isPaused = true),
                    waiting = WaitingWalks(isLoaded = true),
                    needsPermission = false,
                    actions = WatchRecordingActions(),
                    nowEpochMillis = { nowEpochMillis },
                    zone = ZoneOffset.UTC
                )
            }
        }

        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12:34", spoken = "Time hiking 12:34")

        nowEpochMillis += FIVE_SECONDS_MILLIS
        composeRule.mainClock.advanceTimeBy(FIVE_SECONDS_MILLIS)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12:34", spoken = "Time hiking 12:34")

        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(0)

        nowEpochMillis += TWO_MINUTES_FIFTEEN_SECONDS_MILLIS
        composeRule.mainClock.advanceTimeBy(TWO_MINUTES_FIFTEEN_SECONDS_MILLIS)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        ambientModeManager.enterInteractive()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12:34", spoken = "Time hiking 12:34")
    }

    @Test
    fun phoneClockSuspendsSecondsInAmbientAndReturnsToAnchorWithoutReplayingTicks() {
        var nowMonotonicMillis = 0L
        var clockReads = 0
        composeRule.setContent {
            WatchHost {
                PhoneRecordingScreen(
                    state = phoneState(WatchPhoneRecordingState.RECORDING),
                    onPress = { _, _ -> },
                    onAcknowledgeRefusal = {},
                    nowMonotonicMillis = {
                        clockReads += 1
                        nowMonotonicMillis
                    }
                )
            }
        }

        composeRule.onNodeWithText("On your phone").assertIsDisplayed()
        assertClock(WatchTestTags.CLOCK, text = "12:34", spoken = "Time hiking 12:34")

        nowMonotonicMillis += ONE_SECOND_MILLIS
        composeRule.mainClock.advanceTimeBy(ONE_SECOND_MILLIS)
        assertClock(WatchTestTags.CLOCK, text = "12:35", spoken = "Time hiking 12:35")

        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("On your phone").assertIsDisplayed()
        composeRule.onNodeWithTag(TIME_TEXT_TAG).assertIsDisplayed()
        assertClock(WatchTestTags.CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(1)

        // No second-level ticking while in ambient.
        clockReads = 0
        nowMonotonicMillis += THIRTY_SECONDS_MILLIS
        composeRule.mainClock.advanceTimeBy(THIRTY_SECONDS_MILLIS)
        assertThat(clockReads).isEqualTo(0)
        assertClock(WatchTestTags.CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        // Crossing an hour on an ambient tick formats hours and minutes cleanly.
        nowMonotonicMillis = ONE_HOUR_MILLIS
        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertClock(WatchTestTags.CLOCK, text = "1\u00A0h 12\u00A0min", spoken = "Time hiking 1 hour 12 minutes")

        // Returning to interactive draws the exact current time immediately without replaying ticks.
        nowMonotonicMillis += TWO_MINUTES_FIFTEEN_SECONDS_MILLIS
        clockReads = 0
        ambientModeManager.enterInteractive()
        composeRule.waitForIdle()
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(0)
        assertThat(clockReads).isEqualTo(1)
        assertClock(WatchTestTags.CLOCK, text = "1:14:49", spoken = "Time hiking 1:14:49")

        nowMonotonicMillis += ONE_SECOND_MILLIS
        composeRule.mainClock.advanceTimeBy(ONE_SECOND_MILLIS)
        assertClock(WatchTestTags.CLOCK, text = "1:14:50", spoken = "Time hiking 1:14:50")
    }

    @Test
    fun phoneClockPausedKeepsStatusDistinctionAndNeverTicks() {
        var nowMonotonicMillis = 0L
        composeRule.setContent {
            WatchHost {
                PhoneRecordingScreen(
                    state = phoneState(WatchPhoneRecordingState.PAUSED),
                    onPress = { _, _ -> },
                    onAcknowledgeRefusal = {},
                    nowMonotonicMillis = { nowMonotonicMillis }
                )
            }
        }

        composeRule.onNodeWithText("Paused on your phone").assertIsDisplayed()
        assertClock(WatchTestTags.CLOCK, text = "12:34", spoken = "Time hiking 12:34")

        nowMonotonicMillis += FIVE_SECONDS_MILLIS
        composeRule.mainClock.advanceTimeBy(FIVE_SECONDS_MILLIS)
        assertClock(WatchTestTags.CLOCK, text = "12:34", spoken = "Time hiking 12:34")

        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paused on your phone").assertIsDisplayed()
        assertClock(WatchTestTags.CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(0)

        nowMonotonicMillis += TWO_MINUTES_FIFTEEN_SECONDS_MILLIS
        composeRule.mainClock.advanceTimeBy(TWO_MINUTES_FIFTEEN_SECONDS_MILLIS)
        assertClock(WatchTestTags.CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        ambientModeManager.enterInteractive()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paused on your phone").assertIsDisplayed()
        assertClock(WatchTestTags.CLOCK, text = "12:34", spoken = "Time hiking 12:34")
    }

    @Test
    fun watchClockInAmbientWaitsForTheTickThroughFixAnchorsButReadsPauseResumeAndNewWalkAtOnce() {
        var nowEpochMillis = WatchRecordingFixtures.START_MILLIS
        var clockReads = 0
        var state by mutableStateOf(WatchRecordingFixtures.active(isPaused = false))
        composeRule.setContent {
            WatchHost {
                WatchRecordingScreen(
                    state = state,
                    waiting = WaitingWalks(isLoaded = true),
                    needsPermission = false,
                    actions = WatchRecordingActions(),
                    nowEpochMillis = {
                        clockReads += 1
                        nowEpochMillis
                    },
                    zone = ZoneOffset.UTC
                )
            }
        }
        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        // Each accepted fix publishes a fresh anchor; ambient does not read the clock for it.
        clockReads = 0
        repeat(3) { fix ->
            nowEpochMillis += THIRTY_SECONDS_MILLIS
            state = publishedAt(state, nowEpochMillis, distanceMeters = (fix + 1) * 10.0)
            composeRule.waitForIdle()
        }
        assertThat(clockReads).isEqualTo(0)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        // The next ambient tick reads the latest anchor.
        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(1)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "14\u00A0min", spoken = "Time hiking 14 minutes")

        // A pause reads at once and stops ambient ticks; a resume reads at once and subscribes again.
        nowEpochMillis += THIRTY_SECONDS_MILLIS
        state = publishedAt(state, nowEpochMillis, isRunning = false)
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(2)
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(0)
        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "14\u00A0min", spoken = "Time hiking 14 minutes")

        nowEpochMillis += TWO_MINUTES_FIFTEEN_SECONDS_MILLIS
        state = publishedAt(state, nowEpochMillis, isRunning = true)
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(3)
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(CLOCK_AND_FIGURES)
        composeRule.onNodeWithText("On this watch").assertIsDisplayed()

        // A different walk reads its own clock at once.
        state = WatchRecordingFixtures.active(walkId = "walk-2", activeMillis = 60_000L)
        nowEpochMillis = WatchRecordingFixtures.START_MILLIS
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(4)
        assertClock(WatchTestTags.RECORD_CLOCK, text = "1\u00A0min", spoken = "Time hiking 1 minute")
    }

    @Test
    fun watchFiguresInAmbientWaitForTheTickThroughFixesAndShowAnAutomaticPauseAtOnce() {
        val start = WatchRecordingFixtures.START_MILLIS
        var state by mutableStateOf(
            WatchRecordingFixtures.active(distanceMeters = 1_000.0, climbMeters = 50.0, averageSpeedMps = 1.0)
        )
        composeRule.setContent {
            WatchHost {
                WatchRecordingScreen(
                    state = state,
                    waiting = WaitingWalks(isLoaded = true),
                    needsPermission = false,
                    actions = WatchRecordingActions(),
                    nowEpochMillis = { start },
                    zone = ZoneOffset.UTC
                )
            }
        }
        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        assertFigures(distance = "1.0\u00A0km", climb = "50\u00A0m", speed = "3.6\u00A0km/h")

        // A fix: nothing moves until the next ambient tick, and then all of it does.
        state = state.copy(distanceMeters = 1_500.0, climbMeters = 80.0, averageSpeedMps = 1.5)
        composeRule.waitForIdle()
        assertFigures(distance = "1.0\u00A0km", climb = "50\u00A0m", speed = "3.6\u00A0km/h")
        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertFigures(distance = "1.5\u00A0km", climb = "80\u00A0m", speed = "5.4\u00A0km/h")

        // A pause it made itself takes the rest's scatter back, and is not kept from the screen.
        state = publishedAt(state, start, isRunning = false, distanceMeters = 1_400.0).copy(isAutoPaused = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Auto-paused").assertExists()
        assertFigures(distance = "1.4\u00A0km", climb = "80\u00A0m", speed = "5.4\u00A0km/h")

        // Walking on is shown at once, and so is what a fix brings once the wrist is up again.
        state = publishedAt(state, start, isRunning = true).copy(isAutoPaused = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("On this watch").assertExists()
        state = state.copy(distanceMeters = 1_700.0)
        composeRule.waitForIdle()
        assertFigures(distance = "1.4\u00A0km", climb = "80\u00A0m", speed = "5.4\u00A0km/h")
        ambientModeManager.enterInteractive()
        composeRule.waitForIdle()
        assertFigures(distance = "1.7\u00A0km", climb = "80\u00A0m", speed = "5.4\u00A0km/h")
    }

    @Test
    fun phoneClockInAmbientWaitsForTheTickThroughNewReadingsButReadsPauseAndNewRecordingAtOnce() {
        var nowMonotonicMillis = 0L
        var clockReads = 0
        var state by mutableStateOf(phoneState(WatchPhoneRecordingState.RECORDING))
        composeRule.setContent {
            WatchHost {
                PhoneRecordingScreen(
                    state = state,
                    onPress = { _, _ -> },
                    onAcknowledgeRefusal = {},
                    nowMonotonicMillis = {
                        clockReads += 1
                        nowMonotonicMillis
                    }
                )
            }
        }
        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        assertClock(WatchTestTags.CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        // The phone's routine readings carry new anchors; ambient leaves them to the next tick.
        clockReads = 0
        repeat(3) { update ->
            nowMonotonicMillis += THIRTY_SECONDS_MILLIS
            state = state.received(
                phoneReading(
                    WatchPhoneRecordingState.RECORDING,
                    elapsedSeconds = INITIAL_ELAPSED_SECONDS + nowMonotonicMillis / 1_000.0,
                    updatedAt = update + 2L
                ),
                atMonotonicMillis = nowMonotonicMillis
            )
            composeRule.waitForIdle()
        }
        assertThat(clockReads).isEqualTo(0)
        assertClock(WatchTestTags.CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")

        ambientModeManager.dispatchAmbientTick()
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(1)
        assertClock(WatchTestTags.CLOCK, text = "14\u00A0min", spoken = "Time hiking 14 minutes")

        // A pause from the phone reads at once and keeps the paused header.
        state = state.received(
            phoneReading(WatchPhoneRecordingState.PAUSED, elapsedSeconds = 900.0, updatedAt = 10L),
            atMonotonicMillis = nowMonotonicMillis
        )
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(2)
        composeRule.onNodeWithText("Paused on your phone").assertIsDisplayed()
        assertClock(WatchTestTags.CLOCK, text = "15\u00A0min", spoken = "Time hiking 15 minutes")

        // A new recording on the phone reads its own clock at once.
        state = state.received(
            phoneReading(
                WatchPhoneRecordingState.RECORDING,
                elapsedSeconds = 60.0,
                updatedAt = 11L,
                token = "session-b"
            ),
            atMonotonicMillis = nowMonotonicMillis
        )
        composeRule.waitForIdle()
        assertThat(clockReads).isEqualTo(3)
        assertClock(WatchTestTags.CLOCK, text = "1\u00A0min", spoken = "Time hiking 1 minute")
    }

    @Test
    fun watchRootHandsAmbientStateToTheRecordingClockAndKeepsTheTimeOfDay() {
        composeRule.setContent {
            WatchRoot(ambientModeManager = ambientModeManager) {
                WatchRecordingScreen(
                    state = WatchRecordingFixtures.active(isPaused = false),
                    waiting = WaitingWalks(isLoaded = true),
                    needsPermission = false,
                    actions = WatchRecordingActions(),
                    nowEpochMillis = { WatchRecordingFixtures.START_MILLIS },
                    zone = ZoneOffset.UTC
                )
            }
        }
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12:34", spoken = "Time hiking 12:34")

        ambientModeManager.enterAmbient()
        composeRule.waitForIdle()
        assertClock(WatchTestTags.RECORD_CLOCK, text = "12\u00A0min", spoken = "Time hiking 12 minutes")
        assertThat(ambientModeManager.ambientTickListenerCount).isEqualTo(CLOCK_AND_FIGURES)
    }

    @Composable
    private fun WatchHost(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalAmbientModeManager provides ambientModeManager) {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold(
                    timeText = { TimeText(timeSource = FixedTimeSource, modifier = Modifier.testTag(TIME_TEXT_TAG)) }
                ) {
                    content()
                }
            }
        }
    }

    private fun phoneState(state: WatchPhoneRecordingState) = WatchPhoneLinkState().received(
        phoneReading(state, elapsedSeconds = INITIAL_ELAPSED_SECONDS, updatedAt = 1L),
        atMonotonicMillis = 0L
    )

    private fun phoneReading(
        state: WatchPhoneRecordingState,
        elapsedSeconds: Double,
        updatedAt: Long,
        token: String = "session-a"
    ) = WatchPhoneRecording(
        state = state,
        elapsedSeconds = elapsedSeconds,
        distanceMeters = 2_414.0,
        distanceUnit = DistanceUnit.METRIC,
        trailName = "Thumsee Loop",
        updatedAtEpochMillis = updatedAt,
        recordingToken = token
    )

    /** What the recorder publishes after a fix, a pause, or a resume: a fresh anchor at [nowEpochMillis]. */
    private fun publishedAt(
        state: WatchRecordingState.Active,
        nowEpochMillis: Long,
        isRunning: Boolean = state.clock.isRunning,
        distanceMeters: Double = state.distanceMeters
    ) = state.copy(
        clock = WatchWalkClock(
            activeMillisAtAnchor = state.clock.activeMillisAt(nowEpochMillis),
            anchorEpochMillis = nowEpochMillis,
            isRunning = isRunning
        ),
        distanceMeters = distanceMeters
    )

    private fun assertFigures(distance: String, climb: String, speed: String) {
        val list = composeRule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasTestTag(WatchTestTags.RECORD_CLOCK))
        composeRule.onNodeWithText(distance).assertExists()
        list.performScrollToNode(hasTestTag(WatchTestTags.RECORD_CLIMB))
        composeRule.onNode(hasText(climb), useUnmergedTree = true).assertExists()
        list.performScrollToNode(hasTestTag(WatchTestTags.RECORD_AVERAGE_SPEED))
        composeRule.onNode(hasText(speed), useUnmergedTree = true).assertExists()
        list.performScrollToNode(hasTestTag(WatchTestTags.RECORD_CLOCK))
    }

    private fun assertClock(tag: String, text: String, spoken: String) {
        composeRule.onNodeWithTag(tag)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(text))))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(spoken)))
    }

    private class FakeAmbientModeManager(initial: AmbientMode = AmbientMode.Interactive) : AmbientModeManager {
        private val listeners = mutableListOf<() -> Unit>()

        override var currentAmbientMode: AmbientMode by mutableStateOf(initial)

        val ambientTickListenerCount: Int
            get() = listeners.size

        override suspend fun withAmbientTick(block: () -> Unit): Nothing {
            listeners += block
            try {
                awaitCancellation()
            } finally {
                listeners -= block
            }
        }

        fun enterAmbient() {
            currentAmbientMode = AmbientMode.Ambient(
                isBurnInProtectionRequired = true,
                isLowBitAmbientSupported = false
            )
        }

        fun enterInteractive() {
            currentAmbientMode = AmbientMode.Interactive
        }

        fun dispatchAmbientTick() {
            listeners.toList().forEach { it() }
        }
    }

    private object FixedTimeSource : TimeSource {
        @Composable
        override fun currentTime(): String = "10:10"
    }

    private companion object {
        const val TIME_TEXT_TAG = "time_text"
        const val INITIAL_ELAPSED_SECONDS = 754.0

        /** What the watch's own recording redraws with an ambient tick. */
        const val CLOCK_AND_FIGURES = 2
        const val ONE_SECOND_MILLIS = 1_000L
        const val FIVE_SECONDS_MILLIS = 5_000L
        const val THIRTY_SECONDS_MILLIS = 30_000L
        const val TWO_MINUTES_FIFTEEN_SECONDS_MILLIS = 135_000L
        const val ONE_HOUR_MILLIS = 3_600_000L
    }
}
