package app.openhikes.watch

import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import javax.inject.Inject

/**
 * Takes the watch's asks for map pictures along a trail it was sent, and queues each for
 * [WatchTrailMapDrawer]. Play services wakes OpenHikes for one while it is not running: the manifest
 * listens for [WatchLinkPaths.TRAIL_MAP_REQUEST].
 */
class WatchTrailMapReceiver @Inject constructor(private val queue: WatchTrailMapQueue) : WearableLinkReceiver {
    override fun receive(message: WearableMessage) {
        if (message.path != WatchLinkPaths.TRAIL_MAP_REQUEST) return
        if (WatchTrailMapCodec.decodeRequest(message.payload) == null) return
        queue.enqueue(message.sourceNodeId, message.payload)
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) = Unit
}
