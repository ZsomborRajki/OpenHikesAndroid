package app.openhikes.wear.trail

import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import javax.inject.Inject

/**
 * Hands trails and removals from the phone to [WatchTrailRepository], including while the watch
 * app is not running, and asks whether the kept trails are current when the phone comes back.
 */
class TrailLinkReceiver @Inject constructor(private val repository: WatchTrailRepository) : WearableLinkReceiver {
    override fun receive(message: WearableMessage) {
        if (message.path == WatchLinkPaths.TRAIL || message.path == WatchLinkPaths.TRAIL_GONE) {
            repository.receive(message)
        }
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) {
        if (capability == WatchLinkPaths.PHONE_CAPABILITY && isNearbyReachable) repository.checkWithPhone()
    }
}
