package app.openhikes.core.map

import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

/**
 * Policy governing interactive foreground map style/tile requests.
 */
interface MapNetworkPolicy {
    /**
     * `true` when foreground interactive map requests are permitted by connectivity, Data Saver,
     * and launch overrides.
     */
    val allowsInteractiveMapRequests: StateFlow<Boolean>
}

@Singleton
internal class AndroidMapNetworkPolicy @Inject constructor(tileNetworkPolicy: TileNetworkPolicy) : MapNetworkPolicy {
    override val allowsInteractiveMapRequests: StateFlow<Boolean> =
        tileNetworkPolicy.allowsInteractiveRequests
}
