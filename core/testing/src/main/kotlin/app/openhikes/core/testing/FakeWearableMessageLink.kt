package app.openhikes.core.testing

import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * In-memory [WearableMessageLink] so phone and watch tests never touch Play services.
 *
 * Holds the nearby peers per capability, records every sent message in order, and lets a test
 * deliver incoming messages with [deliver].
 */
@Singleton
class FakeWearableMessageLink @Inject constructor() : WearableMessageLink {
    private val incoming = MutableSharedFlow<WearableMessage>(extraBufferCapacity = 64)
    private val peersByCapability = mutableMapOf<String, List<String>>()
    private val sentMessages = mutableListOf<SentMessage>()

    /** When `false`, every send reports the link could not take it. */
    var deliversSends: Boolean = true

    override val messages: Flow<WearableMessage> = incoming.asSharedFlow()

    val sent: List<SentMessage>
        get() = synchronized(sentMessages) { sentMessages.toList() }

    fun setNearbyPeers(capability: String, nodeIds: List<String>) {
        synchronized(peersByCapability) { peersByCapability[capability] = nodeIds }
    }

    fun sentTo(path: String): List<SentMessage> = sent.filter { it.path == path }

    fun clearSent() {
        synchronized(sentMessages) { sentMessages.clear() }
    }

    /** Delivers [payload] as if it arrived from [sourceNodeId]. */
    suspend fun deliver(sourceNodeId: String, path: String, payload: ByteArray) {
        incoming.emit(WearableMessage(sourceNodeId = sourceNodeId, path = path, payload = payload))
    }

    override suspend fun nearbyPeers(capability: String): List<String> =
        synchronized(peersByCapability) { peersByCapability[capability].orEmpty() }

    override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
        if (!deliversSends) return false
        synchronized(sentMessages) { sentMessages += SentMessage(nodeId = nodeId, path = path, payload = payload) }
        return true
    }

    class SentMessage(val nodeId: String, val path: String, val payload: ByteArray)
}
