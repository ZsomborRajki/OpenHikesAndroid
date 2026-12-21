package app.openhikes.wear.link

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneLinkReceiverTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
    }

    private fun TestScope.repository() = PhoneRecordingRepository(
        link = link,
        clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)

            override fun monotonicMillis(): Long = testScheduler.currentTime
        },
        scope = backgroundScope
    )

    @Test
    fun onlyThePhoneCapabilityMovesTheMirror() = runTest {
        val repository = repository()
        val sender = WatchWalkSender(
            link = link,
            outbox = InMemoryWatchWalkOutbox(),
            retryScheduler = FakeWatchWalkRetryScheduler(),
            recordingCheck = { false },
            appVersion = 1L,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            scope = backgroundScope
        )
        val receiver = PhoneLinkReceiver(repository, sender)

        receiver.peerReachabilityChanged("some_other_capability", isNearbyReachable = true)
        runCurrent()
        assertThat(link.sent).isEmpty()

        receiver.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(1)

        receiver.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = false)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)
    }
}
