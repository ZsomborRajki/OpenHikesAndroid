package app.openhikes.core.wearable

import android.content.Context
import android.net.Uri
import com.google.android.gms.common.api.GoogleApi
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node

/** Play services that come and go, with one watch nearby. Their clients fail a test that reaches them too early. */
internal class FakeWearablePlayServices(context: Context) : WearablePlayServices {
    var available = false

    /** Brings them back right after the next check found them away. */
    var comesBackAfterCheck = false
    var checks = 0
        private set

    private val messages = FakeMessageClient(context)
    private val capabilities = FakeCapabilityClient(context)

    override val messageClient: MessageClient
        get() = messages.also { check(available) { "No Play services" } }
    override val capabilityClient: CapabilityClient
        get() = capabilities.also { check(available) { "No Play services" } }

    val listeners: Int
        get() = messages.listeners.size
    val sentPaths: List<String>
        get() = messages.sentPaths

    override fun isAvailable(): Boolean {
        checks++
        val answer = available
        if (comesBackAfterCheck) available = true
        return answer
    }

    fun deliver(path: String, payload: ByteArray) {
        messages.listeners.toList().forEach { it.onMessageReceived(ReceivedMessage(path, payload)) }
    }

    companion object {
        const val WATCH = "watch-node"
    }
}

private class ReceivedMessage(private val path: String, private val payload: ByteArray) : MessageEvent {
    override fun getRequestId(): Int = 1
    override fun getPath(): String = path
    override fun getData(): ByteArray = payload
    override fun getSourceNodeId(): String = FakeWearablePlayServices.WATCH
}

@Suppress("ForbiddenVoid") // The Play client's own Java return types.
private class FakeMessageClient(context: Context) : MessageClient(context, GoogleApi.Settings.DEFAULT_SETTINGS) {
    val listeners = mutableListOf<OnMessageReceivedListener>()
    val sentPaths = mutableListOf<String>()

    override fun sendMessage(nodeId: String, path: String, data: ByteArray?): Task<Int> {
        sentPaths += path
        return Tasks.forResult(1)
    }

    override fun addListener(listener: OnMessageReceivedListener): Task<Void> {
        listeners += listener
        return Tasks.forResult(null)
    }

    override fun removeListener(listener: OnMessageReceivedListener): Task<Boolean> =
        Tasks.forResult(listeners.remove(listener))

    override fun addListener(listener: OnMessageReceivedListener, uri: Uri, filterType: Int): Task<Void> = unused()
    override fun sendRequest(nodeId: String, path: String, data: ByteArray?): Task<ByteArray> = unused()
    override fun addRpcService(service: RpcService, path: String): Task<Void> = unused()
    override fun addRpcService(service: RpcService, path: String, nodeId: String): Task<Void> = unused()
    override fun removeRpcService(service: RpcService): Task<Boolean> = unused()
}

@Suppress("ForbiddenVoid") // The Play client's own Java return types.
private class FakeCapabilityClient(context: Context) : CapabilityClient(context, GoogleApi.Settings.DEFAULT_SETTINGS) {
    override fun getCapability(capability: String, nodeFilter: Int): Task<CapabilityInfo> =
        Tasks.forResult(NearbyWatch(capability))

    override fun getAllCapabilities(nodeFilter: Int): Task<Map<String, CapabilityInfo>> = unused()
    override fun addLocalCapability(capability: String): Task<Void> = unused()
    override fun removeLocalCapability(capability: String): Task<Void> = unused()
    override fun addListener(listener: OnCapabilityChangedListener, capability: String): Task<Void> = unused()
    override fun addListener(listener: OnCapabilityChangedListener, uri: Uri, filterType: Int): Task<Void> = unused()
    override fun removeListener(listener: OnCapabilityChangedListener, capability: String): Task<Boolean> = unused()
    override fun removeListener(listener: OnCapabilityChangedListener): Task<Boolean> = unused()
}

private class NearbyWatch(private val capability: String) :
    CapabilityInfo,
    Node {
    override fun getName(): String = capability
    override fun getNodes(): Set<Node> = setOf(this)
    override fun getId(): String = FakeWearablePlayServices.WATCH
    override fun getDisplayName(): String = "Watch"
    override fun isNearby(): Boolean = true
}

private fun unused(): Nothing = error("Not used by the link")
