package app.openhikes.wear.link

import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import javax.inject.Inject

/**
 * Hands the phone's messages to [PhoneRecordingRepository], including while the watch app is not
 * running, so the tile and the ongoing activity follow a hike started on the phone.
 *
 * Like the watch's other receivers it hears the phone only through `:core:wearable`'s listener
 * service: the watch registers no live listener, so nothing is handled twice.
 */
class PhoneLinkReceiver @Inject constructor(
    private val repository: PhoneRecordingRepository,
    private val sender: WatchWalkSender
) : WearableLinkReceiver {
    override fun receive(message: WearableMessage) {
        if (repository.receive(message)) sender.phoneRecordingEnded(message.sourceNodeId)
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) {
        if (capability == WatchLinkPaths.PHONE_CAPABILITY) {
            repository.phoneReachabilityChanged(isReachable = isNearbyReachable)
        }
    }
}
