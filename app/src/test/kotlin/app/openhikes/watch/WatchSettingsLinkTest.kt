package app.openhikes.watch

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchSettingsLinkTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
    }
    private val settings = FakeUserSettingsRepository()

    private fun TestScope.startLink() {
        WatchSettingsLink(link, settings, backgroundScope).start()
        runCurrent()
    }

    /** What each watch was told, in order. */
    private fun told(): List<Pair<String, Boolean?>> = link.sent.map { message ->
        assertThat(message.path).isEqualTo(WatchLinkPaths.SETTINGS)
        message.nodeId to WatchLinkCodec.decodeAutoPauseSetting(message.payload)
    }

    private suspend fun TestScope.ask(from: String) {
        link.deliver(from, WatchLinkPaths.RECORDING_REQUEST, WatchLinkCodec.encodeRecordingRequest())
        runCurrent()
    }

    @Test
    fun aNearbyWatchHearsTheSwitchAsTheAppStartsAndEachTimeItIsTurned() = runTest {
        startLink()
        assertThat(told()).containsExactly(WATCH to true)

        settings.setAutoPauseEnabled(false)
        runCurrent()
        settings.setHikeRemindersEnabled(false)
        runCurrent()

        assertThat(told()).containsExactly(WATCH to true, WATCH to false).inOrder()
    }

    @Test
    fun aWatchThatMissedAChangeHearsItWhenItNextAsks() = runTest {
        startLink()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        settings.setAutoPauseEnabled(false)
        runCurrent()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(OTHER_WATCH, WATCH))
        link.clearSent()

        ask(from = WATCH)

        assertThat(told()).containsExactly(WATCH to false)
    }

    /** The one message Play services starts the phone app for: a start tells every nearby watch too. */
    @Test
    fun aWatchThatOffersAHikeHearsTheSwitchToo() = runTest {
        startLink()
        settings.setAutoPauseEnabled(false)
        runCurrent()
        link.clearSent()

        link.deliver(WATCH, WatchLinkPaths.WALK_OFFER, ByteArray(0))
        runCurrent()

        assertThat(told()).containsExactly(WATCH to false)
    }

    @Test
    fun aNodeThatIsNotNearbyIsNotAnswered() = runTest {
        startLink()
        link.clearSent()

        ask(from = OTHER_WATCH)
        link.deliver(WATCH, WatchLinkPaths.RECORDING_REQUEST, "nope".encodeToByteArray())
        runCurrent()

        assertThat(told()).isEmpty()
    }

    private companion object {
        const val WATCH = "watch-1"
        const val OTHER_WATCH = "watch-2"
    }
}
