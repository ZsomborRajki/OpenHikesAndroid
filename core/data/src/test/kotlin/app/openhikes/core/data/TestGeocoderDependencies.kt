package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Fake platform geocoder that records each request, so a test can prove a lookup never left the
 * app. By default it immediately answers with [addresses]. Tests may deliver callbacks themselves.
 */
internal class TestGeocoderBackend(var addresses: List<Address> = emptyList()) :
    ForwardGeocoderBackend,
    ReverseGeocoderBackend {
    val forwardQueries = mutableListOf<String>()
    val forwardBounds = mutableListOf<GeoBoundingBox?>()
    val reverseCoordinates = mutableListOf<GeoCoordinate>()
    val forwardListeners = mutableListOf<Geocoder.GeocodeListener>()
    val reverseListeners = mutableListOf<Geocoder.GeocodeListener>()
    var respondsImmediately = true

    override fun isPresent(): Boolean = true

    override fun lookup(
        context: Context,
        locale: Locale,
        query: String,
        maxResults: Int,
        bounds: GeoBoundingBox?,
        listener: Geocoder.GeocodeListener
    ) {
        forwardQueries += query
        forwardBounds += bounds
        forwardListeners += listener
        if (respondsImmediately) listener.onGeocode(addresses.take(maxResults).toMutableList())
    }

    override fun lookup(
        context: Context,
        locale: Locale,
        coordinate: GeoCoordinate,
        maxResults: Int,
        listener: Geocoder.GeocodeListener
    ) {
        reverseCoordinates += coordinate
        reverseListeners += listener
        if (respondsImmediately) listener.onGeocode(addresses.take(maxResults).toMutableList())
    }
}

/** [TileNetworkPolicy] whose conditions a test sets directly and that decides with the real evaluator. */
internal class TestTileNetworkPolicy(initialConditions: TileNetworkConditions = TileNetworkConditions()) :
    TileNetworkPolicy {
    private val conditionsFlow = MutableStateFlow(initialConditions)
    private val interactiveFlow = MutableStateFlow(allowsInteractive(initialConditions))

    override val conditions: StateFlow<TileNetworkConditions> = conditionsFlow.asStateFlow()
    override val allowsInteractiveRequests: StateFlow<Boolean> = interactiveFlow.asStateFlow()

    fun setConditions(next: TileNetworkConditions) {
        conditionsFlow.value = next
        interactiveFlow.value = allowsInteractive(next)
    }

    override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
        TileNetworkPolicyEvaluator.evaluate(purpose, conditionsFlow.value)

    private companion object {
        fun allowsInteractive(conditions: TileNetworkConditions): Boolean =
            TileNetworkPolicyEvaluator.evaluate(TileNetworkPurpose.INTERACTIVE, conditions).isAllowed
    }
}

/** Holds every dispatched block until [release], standing in for an IO pool that is busy. */
internal class HeldDispatcher : CoroutineDispatcher() {
    private val held = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        held.addLast(block)
    }

    fun release() {
        while (held.isNotEmpty()) held.removeFirst().run()
    }
}

/** Thumsee near Bad Reichenhall, as the platform geocoder describes it. */
internal val THUMSEE: GeoCoordinate = GeoCoordinate(latitude = 47.7215, longitude = 12.8250)

internal fun thumseeAddress(): Address = Address(Locale.US).apply {
    featureName = "Thumsee"
    locality = "Bad Reichenhall"
    adminArea = "Bavaria"
    countryName = "Germany"
    latitude = THUMSEE.latitude
    longitude = THUMSEE.longitude
    setAddressLine(0, "Thumsee 1, 83435 Bad Reichenhall, Germany")
}
