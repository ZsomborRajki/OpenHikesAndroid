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
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Unified network and power policy for interactive map tiles and speculative offline country downloads.
 */
interface TileNetworkPolicy {
    val conditions: StateFlow<TileNetworkConditions>
    val allowsInteractiveRequests: StateFlow<Boolean>

    fun decide(purpose: TileNetworkPurpose): TileNetworkDecision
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

    private val activeTracker = AtomicReference<SystemNetworkStateTracker?>(null)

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

    override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision {
        val currentConditions = activeTracker.get()?.currentConditions() ?: source.readSnapshot().toConditions()
        return TileNetworkPolicyEvaluator.evaluate(
            purpose = purpose,
            conditions = currentConditions,
            simulatesOffline = launchConfigHolder.current.value.simulatesOffline
        )
    }

    private fun observeSystemConditions(): Flow<TileNetworkConditions> = callbackFlow {
        val tracker = SystemNetworkStateTracker(source.readSnapshot())
        activeTracker.set(tracker)

        val registration = source.register(
            object : SystemNetworkListener {
                override fun onAvailable(networkId: Any) {
                    tracker.onAvailable(networkId)?.let(::trySend)
                }

                override fun onCapabilitiesChanged(networkId: Any, capabilities: ObservedNetworkCapabilities) {
                    tracker.onCapabilitiesChanged(networkId, capabilities)?.let(::trySend)
                }

                override fun onLost(networkId: Any) {
                    tracker.onLost(networkId)?.let(::trySend)
                }

                override fun onDataSaverChanged(isDataSaverEnabled: Boolean) {
                    trySend(tracker.onDataSaverChanged(isDataSaverEnabled))
                }

                override fun onPowerSaveModeChanged(isPowerSaveMode: Boolean) {
                    trySend(tracker.onPowerSaveModeChanged(isPowerSaveMode))
                }

                override fun onThermalSeverityChanged(thermalSeverity: ThermalSeverity) {
                    trySend(tracker.onThermalSeverityChanged(thermalSeverity))
                }
            }
        )

        trySend(tracker.currentConditions())

        awaitClose {
            activeTracker.compareAndSet(tracker, null)
            registration.unregister()
        }
    }
        .distinctUntilChanged()

    companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

internal class SystemNetworkStateTracker(initial: SystemNetworkSnapshot) {
    private val lock = Any()
    private var activeNetworkId: Any? = initial.activeNetworkId
    private var capabilities: ObservedNetworkCapabilities? = initial.capabilities
    private var isDataSaverEnabled: Boolean = initial.isDataSaverEnabled
    private var isPowerSaveMode: Boolean = initial.isPowerSaveMode
    private var thermalSeverity: ThermalSeverity = initial.thermalSeverity

    fun currentConditions(): TileNetworkConditions = synchronized(lock) { toConditions() }

    fun onAvailable(networkId: Any): TileNetworkConditions? = synchronized(lock) {
        if (activeNetworkId == networkId) return null
        activeNetworkId = networkId
        // Capabilities for the new default network arrive in the immediately following
        // onCapabilitiesChanged(networkId, caps); do not query ConnectivityManager synchronously
        // or emit a spurious offline state before capabilities arrive.
        null
    }

    fun onCapabilitiesChanged(networkId: Any, newCapabilities: ObservedNetworkCapabilities): TileNetworkConditions? =
        synchronized(lock) {
            if (activeNetworkId != networkId) return null
            capabilities = newCapabilities
            toConditions()
        }

    fun onLost(networkId: Any): TileNetworkConditions? = synchronized(lock) {
        if (activeNetworkId != networkId) return null
        activeNetworkId = null
        capabilities = null
        toConditions()
    }

    fun onDataSaverChanged(enabled: Boolean): TileNetworkConditions = synchronized(lock) {
        isDataSaverEnabled = enabled
        toConditions()
    }

    fun onPowerSaveModeChanged(enabled: Boolean): TileNetworkConditions = synchronized(lock) {
        isPowerSaveMode = enabled
        toConditions()
    }

    fun onThermalSeverityChanged(severity: ThermalSeverity): TileNetworkConditions = synchronized(lock) {
        thermalSeverity = severity
        toConditions()
    }

    private fun toConditions(): TileNetworkConditions = TileNetworkConditions(
        isOnline = capabilities?.hasInternet == true,
        isMetered = capabilities?.isMetered == true,
        isDataSaverEnabled = isDataSaverEnabled,
        isPowerSaveMode = isPowerSaveMode,
        thermalSeverity = thermalSeverity
    )
}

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

    private fun NetworkCapabilities.toObservedCapabilities(): ObservedNetworkCapabilities = ObservedNetworkCapabilities(
        hasInternet = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        isMetered = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED)
    )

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
