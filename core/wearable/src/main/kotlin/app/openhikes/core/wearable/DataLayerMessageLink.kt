package app.openhikes.core.wearable

import android.content.Context
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.tasks.await

/**
 * [WearableMessageLink] over the Wearable Data Layer's `MessageClient` and `CapabilityClient`.
 *
 * The only class in the project that touches `com.google.android.gms.wearable`. Play services is
 * optional: on a phone without it (or without a paired watch) this has no peers, sends nothing,
 * and never prompts the hiker to install anything, so the rest of the app is unaffected.
 *
 * Peers are filtered to [Node.isNearby], which keeps every message on the direct link between the
 * two devices rather than letting it route through the cloud when they are apart.
 */
@Singleton
class DataLayerMessageLink @Inject constructor(@ApplicationContext private val context: Context) :
    WearableMessageLink {
    private val isPlayServicesAvailable: Boolean by lazy {
        try {
            GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        } catch (_: IllegalStateException) {
            // A build without Play services' manifest metadata (a test runtime, or a repackaged
            // build) has no link either; it must never take the app's process down.
            false
        }
    }
    private val messageClient: MessageClient by lazy { Wearable.getMessageClient(context) }
    private val capabilityClient: CapabilityClient by lazy { Wearable.getCapabilityClient(context) }

    override val messages: Flow<WearableMessage>
        get() = if (isPlayServicesAvailable) liveMessages() else emptyFlow()

    override suspend fun nearbyPeers(capability: String): List<String> {
        if (!isPlayServicesAvailable) return emptyList()
        return try {
            capabilityClient.getCapability(capability, CapabilityClient.FILTER_REACHABLE).await()
                .nodes
                .filter(Node::isNearby)
                .map(Node::getId)
        } catch (_: ApiException) {
            emptyList()
        }
    }

    override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
        if (!isPlayServicesAvailable) return false
        return try {
            messageClient.sendMessage(nodeId, path, payload).await()
            true
        } catch (_: ApiException) {
            false
        }
    }

    private fun liveMessages(): Flow<WearableMessage> = callbackFlow {
        val listener = MessageClient.OnMessageReceivedListener { event ->
            if (event.path.startsWith(PATH_PREFIX)) {
                trySend(WearableMessage(sourceNodeId = event.sourceNodeId, path = event.path, payload = event.data))
            }
        }
        messageClient.addListener(listener)
        awaitClose { messageClient.removeListener(listener) }
    }

    private companion object {
        const val PATH_PREFIX = "/openhikes/"
    }
}
