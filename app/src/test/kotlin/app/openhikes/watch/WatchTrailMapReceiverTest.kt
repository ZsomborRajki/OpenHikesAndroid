package app.openhikes.watch

import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchMapRequest
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchMapBlock
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchTrailMapReceiverTest {
    private val queued = mutableListOf<Pair<String, WatchMapRequest?>>()
    private val receiver = WatchTrailMapReceiver(
        object : WatchTrailMapQueue {
            override fun enqueue(nodeId: String, request: ByteArray) {
                queued += nodeId to WatchTrailMapCodec.decodeRequest(request)
            }
        }
    )
    private val request = WatchMapRequest("hike-1", WatchMapBlock(listOf(TileAddress(16, 34_312, 23_036))))

    @Test
    fun aRequestIsQueuedForTheWatchThatSentIt() {
        receiver.receive(
            WearableMessage("watch", WatchLinkPaths.TRAIL_MAP_REQUEST, WatchTrailMapCodec.encodeRequest(request))
        )

        assertThat(queued).containsExactly("watch" to request)
    }

    @Test
    fun aBrokenRequestAndTheLinksOtherMessagesAreLeftAlone() {
        val payload = WatchTrailMapCodec.encodeRequest(request)

        receiver.receive(WearableMessage("watch", WatchLinkPaths.TRAIL_MAP_REQUEST, payload.copyOf(20)))
        receiver.receive(WearableMessage("watch", WatchLinkPaths.WALK_OFFER, payload))

        assertThat(queued).isEmpty()
    }
}
