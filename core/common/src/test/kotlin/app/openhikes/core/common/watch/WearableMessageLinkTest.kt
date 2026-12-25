package app.openhikes.core.common.watch

import app.openhikes.core.testing.FakeWearableMessageLink
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The rule that a message goes only to a device that is nearby, and only one from such a device counts. */
class WearableMessageLinkTest {
    private val link = FakeWearableMessageLink()

    @Test
    fun aDeviceIsNearbyOnlyWhileTheLinkNamesIt() = runTest {
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf("other-watch", "watch"))
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))

        assertThat(link.isNearbyWatch("watch")).isTrue()
        assertThat(link.isNearbyPhone("phone")).isTrue()
        assertThat(link.isNearbyWatch("stranger")).isFalse()
        assertThat(link.isNearbyPhone("stranger")).isFalse()
        assertThat(link.isNearbyWatch("")).isFalse()
        assertThat(link.isNearbyWatch("WATCH")).isFalse()
    }

    @Test
    fun aNearbyDeviceCountsOnlyAsWhatItIs() = runTest {
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf("watch"))
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))

        assertThat(link.isNearbyPhone("watch")).isFalse()
        assertThat(link.isNearbyWatch("phone")).isFalse()
    }

    @Test
    fun aDeviceThatWentAwayIsNoLongerNearbyAtTheNextAsk() = runTest {
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf("watch"))
        assertThat(link.isNearbyWatch("watch")).isTrue()

        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        assertThat(link.isNearbyWatch("watch")).isFalse()

        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf("watch"))
        assertThat(link.isNearbyWatch("watch")).isTrue()
    }

    @Test
    fun aPeerThatLeavesDuringTheFirstSendIsSkippedButOthersStillHear() = runTest {
        val capability = WatchLinkPaths.WATCH_CAPABILITY
        link.setNearbyPeers(capability, listOf("first", "leaving", "last"))
        val changing = object : WearableMessageLink by link {
            override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
                link.setNearbyPeers(capability, listOf("first", "last"))
                return link.send(nodeId, path, payload)
            }
        }

        assertThat(changing.sendToNearbyPeers(capability, WatchLinkPaths.TRAIL, byteArrayOf())).isTrue()
        assertThat(link.sent.map { it.nodeId }).containsExactly("first", "last").inOrder()
    }

    @Test
    fun withoutPeersNothingIsNearby() = runTest {
        assertThat(link.isNearbyWatch("watch")).isFalse()
        assertThat(link.isNearbyPhone("phone")).isFalse()
    }
}
