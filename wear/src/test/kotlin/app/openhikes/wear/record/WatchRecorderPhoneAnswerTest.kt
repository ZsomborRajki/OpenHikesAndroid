package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * A Start on the watch when the phone has answered before: the screens keep that answer while the
 * phone is asked again, and Start never goes by one about to be replaced, or by one too old.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderPhoneAnswerTest {
    private val clock = TestClock(START_MILLIS)
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
    }
    private val journal = InMemoryWatchJournalStore()
    private lateinit var phone: PhoneRecordingRepository

    private fun TestScope.recorder(): WatchRecorder {
        val hikeClock = HikeClock(clock)
        val io = UnconfinedTestDispatcher(testScheduler)
        val outbox = InMemoryWatchWalkOutbox()
        val location = FakeWatchLocationSource()
        phone = PhoneRecordingRepository(link, clock, backgroundScope)
        val follow = TrailFollowController(
            trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope),
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true

                override fun stop() = Unit
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = backgroundScope
        )
        return WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = {},
            phone = phone,
            follow = follow,
            sender = WatchWalkSender(
                link,
                outbox,
                FakeWatchWalkRetryScheduler(),
                { false },
                1L,
                io,
                backgroundScope
            ),
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = io,
            scope = backgroundScope
        ).also {
            it.load()
            runCurrent()
        }
    }

    private fun phonePush(state: WatchPhoneRecordingState, at: Long = 1L) = WearableMessage(
        sourceNodeId = "phone",
        path = WatchLinkPaths.RECORDING,
        payload = WatchLinkCodec.encodeRecording(WatchPhoneRecording(state = state, updatedAtEpochMillis = at))
    )

    /**
     * The phone began recording after its last answer, and the push that said so was lost. The next
     * ask is out, and the screen goes on saying that nothing records there: Start waits all the same.
     */
    private fun TestScope.assertStartWaitsForTheAnswerUnderWay(recorder: WatchRecorder) {
        assertThat(phone.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        clock.advanceBy(Duration.ofMinutes(1))
        phone.requestReading()
        runCurrent()

        recorder.start()
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        assertThat(journal.bytes).isNull()

        phone.receive(phonePush(WatchPhoneRecordingState.RECORDING, at = 2L))
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.PHONE_RECORDING))
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aPhoneThatBeganRecordingSinceItsSilenceWinsOverAStartWhileItIsAskedAgain() = runTest {
        val recorder = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)

        assertStartWaitsForTheAnswerUnderWay(recorder)
    }

    @Test
    fun aPhoneThatBeganRecordingSinceItSaidItWasNotWinsOverAStartWhileItIsAskedAgain() = runTest {
        val recorder = recorder()
        phone.requestReading()
        runCurrent()
        phone.receive(phonePush(WatchPhoneRecordingState.IDLE))

        assertStartWaitsForTheAnswerUnderWay(recorder)
    }

    @Test
    fun aStartOnAnAnswerFromHoursAgoAsksThePhoneFirst() = runTest {
        val recorder = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        clock.advanceBy(Duration.ofHours(3))

        recorder.start()
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(2)
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        phone.receive(phonePush(WatchPhoneRecordingState.RECORDING))
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.PHONE_RECORDING))
    }

    @Test
    fun aStartThatHearsNothingInTimeBeginsNothingThoughTheLastAnswerWasNotRecording() = runTest {
        val recorder = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        phone.requestReading()
        recorder.start()

        // Asked once more meanwhile, so the phone's silence is counted from later.
        advanceTimeBy(4_000L)
        phone.requestReading()
        advanceTimeBy(3_001L)

        assertThat(phone.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.CHECKING_PHONE))
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aStartWhileThePhoneIsAskedAgainGoesAheadOnceThePhoneStaysSilentOrIsGone() = runTest {
        val silent = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        phone.requestReading()
        silent.start()
        runCurrent()
        assertThat(silent.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        assertThat(silent.state.value).isInstanceOf(WatchRecordingState.Active::class.java)

        journal.bytes = null
        val gone = recorder()
        phone.requestReading()
        gone.start()
        runCurrent()
        assertThat(gone.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        phone.phoneReachabilityChanged(isReachable = false)
        runCurrent()
        assertThat(gone.state.value).isInstanceOf(WatchRecordingState.Active::class.java)
    }
}
