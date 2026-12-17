package app.openhikes.core.testing.android

import app.openhikes.core.map.MapNetworkPolicy
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Deterministic [MapNetworkPolicy] fake: set [allowsInteractiveMapRequests] to simulate a lost
 * connection, Data Saver, or a connection coming back.
 */
class FakeMapNetworkPolicy(allowsRequests: Boolean = true) : MapNetworkPolicy {
    override val allowsInteractiveMapRequests = MutableStateFlow(allowsRequests)
}
