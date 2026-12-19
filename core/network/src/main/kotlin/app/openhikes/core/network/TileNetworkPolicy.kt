package app.openhikes.core.network

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Unified network and power policy for interactive map tiles and speculative offline country downloads.
 */
interface TileNetworkPolicy {
    val conditions: StateFlow<TileNetworkConditions>
    val allowsInteractiveRequests: StateFlow<Boolean>

    fun decide(purpose: TileNetworkPurpose): TileNetworkDecision

    /**
     * The live decision for a one-shot load or render, made right before its I/O. Unlike [decide], it
     * never reads Android's services on the caller: with no observation running it starts the shared
     * one off the caller and answers from its first reconciled state, and the observation then outlives
     * the call briefly so the rest of a burst of tile loads answers from memory.
     */
    suspend fun awaitDecision(purpose: TileNetworkPurpose): TileNetworkDecision = decide(purpose)
}

/**
 * Network capabilities reported by Android's [ConnectivityManager.NetworkCallback] or read for an
 * initial snapshot.
 */
data class ObservedNetworkCapabilities(val hasInternet: Boolean, val isMetered: Boolean)

/**
 * Point-in-time snapshot of Android connectivity, Data Saver, Battery Saver, and thermal state.
 */
data class SystemNetworkSnapshot(
    val activeNetworkId: Any? = null,
    val capabilities: ObservedNetworkCapabilities? = null,
    val isDataSaverEnabled: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val thermalSeverity: ThermalSeverity = ThermalSeverity.NOMINAL
) {
    fun toConditions(): TileNetworkConditions = TileNetworkConditions(
        isOnline = capabilities?.hasInternet == true,
        isMetered = capabilities?.isMetered == true,
        isDataSaverEnabled = isDataSaverEnabled,
        isPowerSaveMode = isPowerSaveMode,
        thermalSeverity = thermalSeverity
    )
}

/**
 * Events delivered by [SystemNetworkSource.register] for a single active Android observation.
 */
interface SystemNetworkListener {
    fun onAvailable(networkId: Any)
    fun onCapabilitiesChanged(networkId: Any, capabilities: ObservedNetworkCapabilities)
    fun onLost(networkId: Any)
    fun onDataSaverChanged(isDataSaverEnabled: Boolean)
    fun onPowerSaveModeChanged(isPowerSaveMode: Boolean)
    fun onThermalSeverityChanged(thermalSeverity: ThermalSeverity)
}

/**
 * Handle returned by [SystemNetworkSource.register] to clean up system callbacks on unsubscribe.
 */
fun interface SystemNetworkRegistration {
    fun unregister()
}

/**
 * Seam over Android's [ConnectivityManager], [PowerManager], and system broadcasts.
 */
interface SystemNetworkSource {
    fun readSnapshot(): SystemNetworkSnapshot
    fun register(listener: SystemNetworkListener): SystemNetworkRegistration
}

@Singleton
class AndroidTileNetworkPolicy @VisibleForTesting constructor(
    private val source: SystemNetworkSource,
    private val launchConfigHolder: LaunchConfigHolder,
    appScope: CoroutineScope,
    private val stopTimeoutMillis: Long = STOP_TIMEOUT_MILLIS
) : TileNetworkPolicy {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        @ApplicationScope appScope: CoroutineScope
    ) : this(
        source = AndroidSystemNetworkSource(context),
        launchConfigHolder = launchConfigHolder,
        appScope = appScope
    )

    private val activeTracker = MutableStateFlow<SystemNetworkStateTracker?>(null)

    override val conditions: StateFlow<TileNetworkConditions> = observeSystemConditions()
        .stateIn(
            scope = appScope,
            started = SharingStarted.WhileSubscribed(stopTimeoutMillis),
            initialValue = source.readSnapshot().toConditions()
        )

    override val allowsInteractiveRequests: StateFlow<Boolean> = combine(
        conditions,
        launchConfigHolder.current.map { it.simulatesOffline }.distinctUntilChanged()
    ) { snapshot, simulatesOffline ->
        TileNetworkPolicyEvaluator.evaluate(
            purpose = TileNetworkPurpose.INTERACTIVE,
            conditions = snapshot,
            simulatesOffline = simulatesOffline
        ).isAllowed
    }
        .distinctUntilChanged()
        .stateIn(
            scope = appScope,
            started = SharingStarted.WhileSubscribed(0L),
            initialValue = TileNetworkPolicyEvaluator.evaluate(
                purpose = TileNetworkPurpose.INTERACTIVE,
                conditions = conditions.value,
                simulatesOffline = launchConfigHolder.current.value.simulatesOffline
            ).isAllowed
        )

    override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision = evaluate(
        purpose = purpose,
        conditions = activeTracker.value?.liveConditions() ?: source.readSnapshot().toConditions()
    )

    override suspend fun awaitDecision(purpose: TileNetworkPurpose): TileNetworkDecision {
        val tracker = activeTracker.value ?: coroutineScope {
            // Subscribing starts the shared observation in the application scope, off this caller;
            // once the lease ends it stays up for the stop timeout so the next loads answer from memory.
            val lease = launch { conditions.collect {} }
            try {
                activeTracker.filterNotNull().first()
            } finally {
                lease.cancel()
            }
        }
        return evaluate(purpose = purpose, conditions = tracker.liveConditions())
    }

    private fun evaluate(purpose: TileNetworkPurpose, conditions: TileNetworkConditions): TileNetworkDecision =
        TileNetworkPolicyEvaluator.evaluate(
            purpose = purpose,
            conditions = conditions,
            simulatesOffline = launchConfigHolder.current.value.simulatesOffline
        )

    private fun observeSystemConditions(): Flow<TileNetworkConditions> = callbackFlow {
        val tracker = SystemNetworkStateTracker(publish = { trySend(it) })
        val registration = source.register(tracker)
        // Read after registering: a change in between reaches the callback or this read, and
        // whatever the callback already reported wins over the read.
        tracker.reconcile(source.readSnapshot())
        activeTracker.value = tracker

        awaitClose {
            activeTracker.compareAndSet(tracker, null)
            registration.unregister()
        }
    }
        .buffer(Channel.CONFLATED)
        .distinctUntilChanged()

    companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/**
 * The state of one Android observation, built only from what its callbacks and broadcasts deliver
 * plus one snapshot read right after registering ([reconcile]).
 *
 * Every change is published under the lock, so a later change can never be overtaken by an earlier
 * one on its way to the renderer. Nothing is published before [reconcile].
 *
 * When the default network hands off, the new network's capabilities are unknown until its own
 * `onCapabilitiesChanged` arrives. [liveConditions], which gate I/O, treat it as metered until then,
 * so Data Saver holds; the published conditions keep the previous network's until then, so the
 * renderer does not swap its basemap for a moment's gap.
 */
internal class SystemNetworkStateTracker(private val publish: (TileNetworkConditions) -> Unit) : SystemNetworkListener {
    private val lock = Any()
    private var isReconciled = false
    private var hasNetworkEvent = false
    private var hasDataSaverEvent = false
    private var hasPowerSaveEvent = false
    private var hasThermalEvent = false
    private var activeNetworkId: Any? = null
    private var liveCapabilities: ObservedNetworkCapabilities? = null
    private var publishedCapabilities: ObservedNetworkCapabilities? = null
    private var isDataSaverEnabled = false
    private var isPowerSaveMode = false
    private var thermalSeverity = ThermalSeverity.NOMINAL

    fun liveConditions(): TileNetworkConditions = synchronized(lock) {
        val capabilities = when {
            activeNetworkId == null -> null
            else -> liveCapabilities ?: PENDING_CAPABILITIES
        }
        conditionsWith(capabilities)
    }

    /** Adopts [snapshot] for whatever no callback or broadcast has reported since registering. */
    fun reconcile(snapshot: SystemNetworkSnapshot) = synchronized(lock) {
        if (!hasNetworkEvent) {
            activeNetworkId = snapshot.activeNetworkId
            liveCapabilities = snapshot.capabilities.takeIf { snapshot.activeNetworkId != null }
            publishedCapabilities = liveCapabilities
        } else if (liveCapabilities == null && activeNetworkId != null && activeNetworkId == snapshot.activeNetworkId) {
            liveCapabilities = snapshot.capabilities
            publishedCapabilities = snapshot.capabilities
        }
        if (!hasDataSaverEvent) isDataSaverEnabled = snapshot.isDataSaverEnabled
        if (!hasPowerSaveEvent) isPowerSaveMode = snapshot.isPowerSaveMode
        if (!hasThermalEvent) thermalSeverity = snapshot.thermalSeverity
        isReconciled = true
        publishLocked()
    }

    override fun onAvailable(networkId: Any) = synchronized(lock) {
        hasNetworkEvent = true
        if (activeNetworkId == networkId) return@synchronized
        activeNetworkId = networkId
        liveCapabilities = null
    }

    override fun onCapabilitiesChanged(networkId: Any, capabilities: ObservedNetworkCapabilities) = synchronized(lock) {
        if (activeNetworkId != networkId) return@synchronized
        hasNetworkEvent = true
        liveCapabilities = capabilities
        publishedCapabilities = capabilities
        publishLocked()
    }

    override fun onLost(networkId: Any) = synchronized(lock) {
        if (activeNetworkId != networkId) return@synchronized
        hasNetworkEvent = true
        activeNetworkId = null
        liveCapabilities = null
        publishedCapabilities = null
        publishLocked()
    }

    override fun onDataSaverChanged(isDataSaverEnabled: Boolean) = synchronized(lock) {
        hasDataSaverEvent = true
        this.isDataSaverEnabled = isDataSaverEnabled
        publishLocked()
    }

    override fun onPowerSaveModeChanged(isPowerSaveMode: Boolean) = synchronized(lock) {
        hasPowerSaveEvent = true
        this.isPowerSaveMode = isPowerSaveMode
        publishLocked()
    }

    override fun onThermalSeverityChanged(thermalSeverity: ThermalSeverity) = synchronized(lock) {
        hasThermalEvent = true
        this.thermalSeverity = thermalSeverity
        publishLocked()
    }

    private fun publishLocked() {
        if (isReconciled) publish(conditionsWith(publishedCapabilities))
    }

    private fun conditionsWith(capabilities: ObservedNetworkCapabilities?): TileNetworkConditions =
        TileNetworkConditions(
            isOnline = capabilities?.hasInternet == true,
            isMetered = capabilities?.isMetered == true,
            isDataSaverEnabled = isDataSaverEnabled,
            isPowerSaveMode = isPowerSaveMode,
            thermalSeverity = thermalSeverity
        )

    private companion object {
        /** A new default network before its own capabilities arrive: online, and metered to be safe. */
        val PENDING_CAPABILITIES = ObservedNetworkCapabilities(hasInternet = true, isMetered = true)
    }
}

/**
 * Only `NOT_METERED` makes a network unmetered, as before this policy was unified: a temporarily
 * unmetered network is still metered for Data Saver and speculative downloads.
 */
internal fun NetworkCapabilities.toObservedCapabilities(): ObservedNetworkCapabilities = ObservedNetworkCapabilities(
    hasInternet = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
    isMetered = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
)

internal class AndroidSystemNetworkSource(private val context: Context) : SystemNetworkSource {
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)
    private val powerManager: PowerManager? =
        context.getSystemService(PowerManager::class.java)

    override fun readSnapshot(): SystemNetworkSnapshot {
        val cm = connectivityManager
        val activeNetwork = cm?.activeNetwork
        val capabilities = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val pm = powerManager
        return SystemNetworkSnapshot(
            activeNetworkId = activeNetwork,
            capabilities = capabilities?.toObservedCapabilities(),
            isDataSaverEnabled = cm?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
            isPowerSaveMode = pm?.isPowerSaveMode == true,
            thermalSeverity = mapThermalSeverity(pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE)
        )
    }

    override fun register(listener: SystemNetworkListener): SystemNetworkRegistration {
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                listener.onAvailable(network)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                listener.onCapabilitiesChanged(network, networkCapabilities.toObservedCapabilities())
            }

            override fun onLost(network: Network) {
                listener.onLost(network)
            }
        }

        val broadcastReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED -> {
                        val isDataSaver = connectivityManager?.restrictBackgroundStatus ==
                            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
                        listener.onDataSaverChanged(isDataSaver)
                    }
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                        listener.onPowerSaveModeChanged(powerManager?.isPowerSaveMode == true)
                    }
                }
            }
        }

        val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
            listener.onThermalSeverityChanged(mapThermalSeverity(status))
        }

        val registeredNetwork = runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback) != null
        }.getOrDefault(false)

        val filter = IntentFilter().apply {
            addAction(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(context, broadcastReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        powerManager?.addThermalStatusListener(thermalListener)

        return SystemNetworkRegistration {
            if (registeredNetwork) {
                runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
            }
            runCatching { context.unregisterReceiver(broadcastReceiver) }
            runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
        }
    }

    private fun mapThermalSeverity(status: Int): ThermalSeverity = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> ThermalSeverity.NOMINAL
        PowerManager.THERMAL_STATUS_LIGHT -> ThermalSeverity.LIGHT
        PowerManager.THERMAL_STATUS_MODERATE -> ThermalSeverity.MODERATE
        PowerManager.THERMAL_STATUS_SEVERE -> ThermalSeverity.SEVERE
        PowerManager.THERMAL_STATUS_CRITICAL,
        PowerManager.THERMAL_STATUS_EMERGENCY,
        PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalSeverity.CRITICAL
        else -> ThermalSeverity.NOMINAL
    }
}
