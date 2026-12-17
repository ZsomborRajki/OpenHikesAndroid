package app.openhikes.core.wearable

import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Hands the Data Layer's messages and capability changes to the app's [WearableLinkReceiver]s,
 * including while the app is not running, so an app module never touches Play services.
 *
 * Not declared in this module's manifest: an app that wants it declares it with its own intent
 * filters (the watch does; the phone listens live through [DataLayerMessageLink] instead), so
 * nothing is handled twice.
 */
@AndroidEntryPoint
class DataLayerListenerService : WearableListenerService() {
    @Inject
    lateinit var receivers: Set<@JvmSuppressWildcards WearableLinkReceiver>

    override fun onMessageReceived(event: MessageEvent) {
        val message = WearableMessage(sourceNodeId = event.sourceNodeId, path = event.path, payload = event.data)
        receivers.forEach { it.receive(message) }
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        val isNearbyReachable = info.nodes.any { it.isNearby }
        receivers.forEach { it.peerReachabilityChanged(info.name, isNearbyReachable) }
    }
}
