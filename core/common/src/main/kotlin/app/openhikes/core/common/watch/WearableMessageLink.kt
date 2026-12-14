package app.openhikes.core.common.watch

import kotlinx.coroutines.flow.Flow

/**
 * One message between the phone and a paired watch.
 */
class WearableMessage(val sourceNodeId: String, val path: String, val payload: ByteArray)

/**
 * The seam over the phone-to-watch link (the Wearable Data Layer's `MessageClient` in production),
 * so neither app's logic ever touches Play services and every test runs against a fake.
 *
 * Messages only, and only to **nearby** peers: a message to a nearby node travels over the direct
 * Bluetooth or Wi-Fi link between the two devices. Nothing goes through `DataClient`, whose items
 * can sync through the cloud, so no account or server ever holds a hiker's recording.
 *
 * A device without Play services, or without a paired watch, simply has no peers.
 */
interface WearableMessageLink {
    /** Messages delivered to this process while it runs. */
    val messages: Flow<WearableMessage>

    /** Node ids of nearby peers that installed OpenHikes and declare [capability]. */
    suspend fun nearbyPeers(capability: String): List<String>

    /** Sends one message; `false` when it could not be handed to the link. */
    suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean
}
