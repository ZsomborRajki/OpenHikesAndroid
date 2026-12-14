package app.openhikes.wear.link

import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Hands the phone's messages to [PhoneRecordingRepository], including while the watch app is not
 * running, so the tile and the ongoing activity follow a hike started on the phone.
 *
 * The watch's only entry for phone messages: it registers no live listener, so nothing is handled
 * twice.
 */
@AndroidEntryPoint
class PhoneLinkListenerService : WearableListenerService() {
    @Inject
    lateinit var repository: PhoneRecordingRepository

    override fun onMessageReceived(event: MessageEvent) {
        repository.receive(WearableMessage(sourceNodeId = event.sourceNodeId, path = event.path, payload = event.data))
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        if (info.name == WatchLinkPaths.PHONE_CAPABILITY) {
            repository.phoneReachabilityChanged(isReachable = info.nodes.any { it.isNearby })
        }
    }
}
