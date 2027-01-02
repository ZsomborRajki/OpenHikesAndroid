package app.openhikes.wear.trail

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Hands trails and removals from the phone to [WatchTrailRepository] and map pictures to
 * [WatchTrailMapRepository], including while the watch app is not running. Asks for the map of a
 * trail once it is kept, and, when the phone comes back, whether the kept trails are current and for
 * the pictures they still lack. When the phone asks, it checks the trails alone: nothing here starts a
 * service, draws a screen or posts a notification.
 */
class TrailLinkReceiver @Inject constructor(
    private val repository: WatchTrailRepository,
    private val maps: WatchTrailMapRepository,
    @ApplicationScope private val scope: CoroutineScope
) : WearableLinkReceiver {
    override fun receive(message: WearableMessage) {
        when (message.path) {
            WatchLinkPaths.TRAIL -> {
                val arriving = repository.receive(message)
                scope.launch {
                    arriving.join()
                    // A trail the hiker sent just now is an ask for its map; a newer copy of one is not.
                    maps.fetch(asked = WatchLinkCodec.decodeTrail(message.payload)?.isRefresh == false)
                }
            }
            WatchLinkPaths.TRAIL_GONE -> {
                repository.receive(message)
                // The pictures go with the trail, also when the removal is what started this process.
                maps.followShelf()
            }
            WatchLinkPaths.TRAIL_CHECK_REQUEST ->
                if (WatchLinkCodec.isTrailCheckRequest(message.payload)) repository.checkWithPhone()
            WatchLinkPaths.TRAIL_MAP_PICTURE -> maps.receive(message)
        }
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) {
        if (capability == WatchLinkPaths.PHONE_CAPABILITY && isNearbyReachable) {
            repository.checkWithPhone()
            maps.fetch(asked = false)
        }
    }
}
