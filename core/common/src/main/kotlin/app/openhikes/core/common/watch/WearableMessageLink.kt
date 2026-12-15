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
 * Messages only, and only to **nearby** peers. Nothing goes through `DataClient`, whose items are
 * stored and synced through the cloud, so no account or server ever holds a hiker's recording.
 *
 * What "nearby" buys, and what it does not: the Data Layer marks a node nearby while it has a
 * direct Bluetooth or Wi-Fi connection, and a message to a nearby node goes over that link. The API
 * does not let a sender pin the route, though, so a link that drops between the check and the send
 * can still carry one message over Google's encrypted relay. Callers therefore check nearness right
 * before every send and on every message received, which narrows that window to a moment; they
 * never answer a node only because it asked.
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
