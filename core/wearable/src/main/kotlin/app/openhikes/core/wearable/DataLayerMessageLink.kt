package app.openhikes.core.wearable

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PatternMatcher
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Node
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.tasks.await

/**
 * [WearableMessageLink] over the Wearable Data Layer's `MessageClient` and `CapabilityClient`.
 *
 * Only this module touches `com.google.android.gms.wearable`. Play services is
 * optional: on a phone without it (or without a paired watch) this has no peers, sends nothing,
 * and never prompts the hiker to install anything, so the rest of the app is unaffected.
 *
 * Play services can also be away for a moment only, such as while they are updated, or be switched on
 * again later. So only a positive answer is kept: [nearbyPeers] and [send] ask again each time, and
 * [messages] waits for Android to say that the Play services package changed. That costs nothing on
 * a phone that never has them, where asking again now and then would go on for good.
 *
 * Peers are filtered to [Node.isNearby], which keeps every message on the direct link between the
 * two devices rather than letting it route through the cloud when they are apart.
 */
@Singleton
class DataLayerMessageLink internal constructor(
    private val context: Context,
    private val playServices: WearablePlayServices
) : WearableMessageLink {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, InstalledPlayServices(context))

    @Volatile
    private var wasAvailable = false

    override val messages: Flow<WearableMessage> = flow {
        if (!isPlayServicesAvailable()) playServicesChanges().first { isPlayServicesAvailable() }
        emitAll(liveMessages())
    }

    override suspend fun nearbyPeers(capability: String): List<String> {
        if (!isPlayServicesAvailable()) return emptyList()
        return try {
            playServices.capabilityClient.getCapability(capability, CapabilityClient.FILTER_REACHABLE).await()
                .nodes
                .filter(Node::isNearby)
                .map(Node::getId)
        } catch (_: ApiException) {
            emptyList()
        }
    }

    override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
        if (!isPlayServicesAvailable()) return false
        return try {
            playServices.messageClient.sendMessage(nodeId, path, payload).await()
            true
        } catch (_: ApiException) {
            false
        }
    }

    private fun isPlayServicesAvailable(): Boolean {
        if (!wasAvailable) wasAvailable = playServices.isAvailable()
        return wasAvailable
    }

    /** Emits once it listens, for a change just before that, and then at each one. */
    private fun playServicesChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val changes = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
            addDataSchemeSpecificPart(
                GoogleApiAvailabilityLight.GOOGLE_PLAY_SERVICES_PACKAGE,
                PatternMatcher.PATTERN_LITERAL
            )
        }
        context.registerReceiver(receiver, changes, Context.RECEIVER_NOT_EXPORTED)
        trySend(Unit)
        awaitClose { context.unregisterReceiver(receiver) }
    }.conflate()

    private fun liveMessages(): Flow<WearableMessage> = callbackFlow {
        val messageClient = playServices.messageClient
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
