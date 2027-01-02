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
 * can still carry one message over Google's encrypted relay. Callers therefore check nearness
 * ([isNearbyWatch], [isNearbyPhone]) right before every send and on every message received, which
 * narrows that window to a moment; they never answer a node only because it asked.
 *
 * A device without Play services, or without a paired watch, simply has no peers.
 */
interface WearableMessageLink {
    /** Messages delivered to this process while it runs; without Play services it waits for them and never ends. */
    val messages: Flow<WearableMessage>

    /** Node ids of nearby peers that installed OpenHikes and declare [capability]. */
    suspend fun nearbyPeers(capability: String): List<String>

    /**
     * Sends one message; `false` when it could not be handed to the link.
     *
     * The message is handed to the link before the first suspension, so a caller that starts this
     * undispatched under a lock knows the handoff happened inside it. A message once handed over
     * cannot be taken back.
     */
    suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean
}

/**
 * Sends to every intended peer, returning whether any handoff succeeded. Discovery covers the
 * first send only. Each send can suspend, so check the next peer anew before handing anything over.
 */
suspend fun WearableMessageLink.sendToNearbyPeers(
    capability: String,
    path: String,
    payload: ByteArray,
    isIntended: (String) -> Boolean = { true }
): Boolean {
    var delivered = false
    for ((index, peer) in nearbyPeers(capability).withIndex()) {
        if (index > 0 && !isNearby(peer, capability)) continue
        if (isIntended(peer) && send(peer, path, payload)) delivered = true
    }
    return delivered
}

/** Whether [nodeId] is a watch with OpenHikes that is nearby at this moment. */
suspend fun WearableMessageLink.isNearbyWatch(nodeId: String): Boolean =
    isNearby(nodeId, WatchLinkPaths.WATCH_CAPABILITY)

/** Whether [nodeId] is a phone with OpenHikes that is nearby at this moment. */
suspend fun WearableMessageLink.isNearbyPhone(nodeId: String): Boolean =
    isNearby(nodeId, WatchLinkPaths.PHONE_CAPABILITY)

/**
 * The one check that lets a message go to a node, or one from it be acted on. The link is asked anew
 * each time, so an answer is good for the next send only and is never kept for a later one.
 */
private suspend fun WearableMessageLink.isNearby(nodeId: String, capability: String): Boolean =
    nodeId in nearbyPeers(capability)

/**
 * Receives what the link delivers while the receiving app may not be running: the peer's messages
 * and changes in whether a peer that declares a capability is nearby.
 *
 * `:core:wearable` hands these over from Play services' listener service, so an app module never
 * touches Play services itself. An app registers one into a Hilt set and declares the listener
 * service for the paths it must hear while not running. The phone registers one for the walks
 * recorded on the watch alone and one for the watch's asks for a trail's map, and hears the link's
 * other messages through [WearableMessageLink.messages] while it runs.
 */
interface WearableLinkReceiver {
    fun receive(message: WearableMessage)

    /** Whether any peer declaring [capability] is now reachable over a nearby link. */
    fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean)
}
