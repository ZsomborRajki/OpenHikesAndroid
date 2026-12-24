package app.openhikes.wear.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingCommand
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.wear.link.PhoneRecordingRepository
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

/**
 * Production watch screen wired to [PhoneRecordingViewModel], [PhoneRecordingRepository],
 * [WatchLinkCodec], and [FakeWearableMessageLink], with explicit save/restore control for
 * activity recreation tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PhoneRecordingWireHarness {
    val scope = TestScope(StandardTestDispatcher())
    val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE_NODE))
    }
    private val clock = object : OpenHikesClock {
        override fun now(): Instant = Instant.ofEpochMilli(scope.testScheduler.currentTime)

        override fun monotonicMillis(): Long = scope.testScheduler.currentTime
    }
    val repository = PhoneRecordingRepository(link = link, clock = clock, scope = scope.backgroundScope)
    val viewModel = PhoneRecordingViewModel(repository)

    private var mounted by mutableStateOf(true)
    private var registry by mutableStateOf(SaveableStateRegistry(restoredValues = null) { true })
    private var nextEpochMillis = 1_000L

    fun mount(composeRule: ComposeContentTestRule) {
        composeRule.setContent {
            if (mounted) {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    val state by viewModel.state.collectAsStateWithLifecycle()
                    OpenHikesWatchTheme(useDynamicColor = false) {
                        AppScaffold {
                            PhoneRecordingScreen(
                                state = state,
                                distanceUnit = DistanceUnit.IMPERIAL,
                                onPress = viewModel::press,
                                onAcknowledgeRefusal = viewModel::acknowledgeRefusal,
                                nowMonotonicMillis = clock::monotonicMillis
                            )
                        }
                    }
                }
            }
        }
    }

    fun deliver(
        state: WatchPhoneRecordingState,
        token: String?,
        distanceMeters: Double = 2_414.0,
        elapsedSeconds: Double = 754.0,
        trailName: String? = "Thumsee Loop",
        autoPaused: Boolean = false
    ) {
        val updatedAt = nextEpochMillis
        nextEpochMillis += 1_000L
        val recording = WatchPhoneRecording(
            state = state,
            elapsedSeconds = elapsedSeconds,
            distanceMeters = distanceMeters,
            distanceUnit = DistanceUnit.IMPERIAL,
            trailName = trailName,
            isAutoPaused = autoPaused,
            updatedAtEpochMillis = updatedAt,
            recordingToken = token
        )
        repository.receive(
            WearableMessage(
                sourceNodeId = PHONE_NODE,
                path = WatchLinkPaths.RECORDING,
                payload = WatchLinkCodec.encodeRecording(recording)
            )
        )
    }

    fun answerLastCommand(state: WatchPhoneRecordingState, token: String?) {
        val last = outgoingCommands().last()
        val updatedAt = nextEpochMillis
        nextEpochMillis += 1_000L
        val outcome = WatchCommandOutcome(
            commandId = last.id,
            recording = WatchPhoneRecording(
                state = state,
                elapsedSeconds = 800.0,
                distanceMeters = 2_500.0,
                distanceUnit = DistanceUnit.IMPERIAL,
                updatedAtEpochMillis = updatedAt,
                recordingToken = token
            )
        )
        repository.receive(
            WearableMessage(
                sourceNodeId = PHONE_NODE,
                path = WatchLinkPaths.COMMAND_OUTCOME,
                payload = WatchLinkCodec.encodeOutcome(outcome)
            )
        )
        scope.runCurrent()
    }

    fun recreate(composeRule: ComposeContentTestRule, whileDestroyed: () -> Unit = {}) {
        var saved: Map<String, List<Any?>>? = null
        composeRule.runOnIdle {
            saved = registry.performSave()
            mounted = false
        }
        composeRule.waitForIdle()
        whileDestroyed()
        composeRule.runOnIdle {
            registry = SaveableStateRegistry(restoredValues = saved) { true }
            mounted = true
        }
        composeRule.waitForIdle()
    }

    fun advanceTime(millis: Long) {
        scope.advanceTimeBy(millis)
        scope.runCurrent()
    }

    fun outgoingCommands(): List<WatchRecordingCommand> {
        scope.runCurrent()
        return link.sentTo(WatchLinkPaths.COMMAND).map { message ->
            checkNotNull(WatchLinkCodec.decodeCommand(message.payload))
        }
    }

    companion object {
        const val PHONE_NODE = "phone-node"
        const val SESSION_A = "session-a"
        const val SESSION_B = "session-b"
    }
}
