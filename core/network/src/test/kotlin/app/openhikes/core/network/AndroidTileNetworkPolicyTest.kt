package app.openhikes.core.network

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidTileNetworkPolicyTest {
    @Test
    fun callbackSequenceIgnoresObsoleteEventsAndFollowsTheCurrentNetwork() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val wifi = "wifi-1"
            val cell = "cell-2"
            val source = FakeSystemNetworkSource(initialSnapshot = unmeteredWifi(wifi))
            val policy = policy(source, appScope)

            val received = mutableListOf<Boolean>()
            val collector = launch(dispatcher) {
                policy.allowsInteractiveRequests.collect { received += it }
            }
            runCurrent()

            assertThat(source.registerCount).isEqualTo(1)
            assertThat(received).containsExactly(true)
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)
            assertThat(policy.decide(TileNetworkPurpose.SPECULATIVE)).isEqualTo(TileNetworkDecision.Allowed)

            val snapshotReadsWhileObserved = source.snapshotReadCount
            repeat(5) { policy.decide(TileNetworkPurpose.INTERACTIVE) }
            assertThat(source.snapshotReadCount).isEqualTo(snapshotReadsWhileObserved)

            // Wi-Fi -> metered cellular with Data Saver.
            val listener = requireNotNull(source.activeListener)
            listener.onAvailable(cell)
            runCurrent()
            assertThat(received).containsExactly(true)

            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            runCurrent()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)
            assertThat(policy.decide(TileNetworkPurpose.SPECULATIVE))
                .isEqualTo(TileNetworkDecision.Denied(TileNetworkDenialReason.CELLULAR_SPECULATIVE))

            listener.onDataSaverChanged(true)
            runCurrent()
            assertThat(received).containsExactly(true, false).inOrder()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE))
                .isEqualTo(TileNetworkDecision.Denied(TileNetworkDenialReason.LOW_DATA_MODE))

            // Capability change on the same network (becomes unmetered, then loses internet, then unmetered again).
            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = true, isMetered = false))
            runCurrent()
            assertThat(received).containsExactly(true, false, true).inOrder()

            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = false, isMetered = false))
            runCurrent()
            assertThat(received).containsExactly(true, false, true, false).inOrder()

            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = true, isMetered = false))
            runCurrent()
            assertThat(received).containsExactly(true, false, true, false, true).inOrder()

            // Late loss and capability change of the old Wi-Fi network are ignored.
            listener.onLost(wifi)
            listener.onCapabilitiesChanged(wifi, ObservedNetworkCapabilities(hasInternet = false, isMetered = true))
            runCurrent()
            assertThat(received).containsExactly(true, false, true, false, true).inOrder()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)

            // Drop to metered + Data Saver, then stop the last collector and wait for cleanup.
            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            runCurrent()
            assertThat(policy.allowsInteractiveRequests.value).isFalse()
            collector.cancel()
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun recoversWithAFreshSnapshotAfterTheLastCollectorStops() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val source = FakeSystemNetworkSource(initialSnapshot = unmeteredWifi("wifi-1"))
            val policy = policy(source, appScope)
            val collector = launch(dispatcher) { policy.allowsInteractiveRequests.collect {} }
            runCurrent()
            val listener = requireNotNull(source.activeListener)
            listener.onAvailable("cell-2")
            listener.onCapabilitiesChanged("cell-2", ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            listener.onDataSaverChanged(true)
            runCurrent()
            assertThat(policy.allowsInteractiveRequests.value).isFalse()

            collector.cancel()
            advanceTimeBy(AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS + 1L)
            runCurrent()
            assertThat(source.unregisterCount).isEqualTo(1)
            assertThat(source.activeListener).isNull()

            // Connectivity recovers to Wi-Fi while no collector is active.
            source.snapshot = unmeteredWifi("wifi-3")
            assertThat(policy.allowsInteractiveRequests.value).isFalse()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)

            // Re-subscribing gets a fresh initial snapshot and registers once.
            val resubscribed = mutableListOf<Boolean>()
            val collector2 = launch(dispatcher) {
                policy.allowsInteractiveRequests.collect { resubscribed += it }
            }
            runCurrent()
            assertThat(source.registerCount).isEqualTo(2)
            assertThat(resubscribed.last()).isTrue()
            collector2.cancel()
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun simultaneousConsumersShareRegistrationAndSpeculativeRespectsPowerAndThermal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val wifi = "wifi-1"
            val source = FakeSystemNetworkSource(
                initialSnapshot = SystemNetworkSnapshot(
                    activeNetworkId = wifi,
                    capabilities = ObservedNetworkCapabilities(hasInternet = true, isMetered = false)
                )
            )
            val launchConfig = LaunchConfigHolder(LaunchConfig.Production)
            val policy = AndroidTileNetworkPolicy(
                source = source,
                launchConfigHolder = launchConfig,
                appScope = appScope,
                stopTimeoutMillis = AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS
            )

            val conditionsCollector = launch(dispatcher) { policy.conditions.collect {} }
            val interactiveCollector = launch(dispatcher) { policy.allowsInteractiveRequests.collect {} }
            runCurrent()
            assertThat(source.registerCount).isEqualTo(1)
            assertThat(source.unregisterCount).isEqualTo(0)

            val listener = requireNotNull(source.activeListener)
            listener.onPowerSaveModeChanged(true)
            runCurrent()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)
            assertThat(policy.decide(TileNetworkPurpose.SPECULATIVE))
                .isEqualTo(TileNetworkDecision.Denied(TileNetworkDenialReason.LOW_POWER_MODE))

            listener.onPowerSaveModeChanged(false)
            listener.onThermalSeverityChanged(ThermalSeverity.SEVERE)
            runCurrent()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)
            assertThat(policy.decide(TileNetworkPurpose.SPECULATIVE))
                .isEqualTo(TileNetworkDecision.Denied(TileNetworkDenialReason.THERMAL))

            launchConfig.mergeWith { it.copy(isUiTesting = true, simulatesOffline = true) }
            runCurrent()
            assertThat(policy.allowsInteractiveRequests.value).isFalse()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE))
                .isEqualTo(TileNetworkDecision.Denied(TileNetworkDenialReason.OFFLINE))

            // Stopping one consumer keeps the shared registration alive.
            conditionsCollector.cancel()
            advanceTimeBy(AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS + 1L)
            runCurrent()
            assertThat(source.unregisterCount).isEqualTo(0)

            // Stopping the last consumer unregisters after the stop timeout.
            interactiveCollector.cancel()
            advanceTimeBy(AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS + 1L)
            runCurrent()
            assertThat(source.unregisterCount).isEqualTo(1)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun androidSystemSourcePreservesDataSaverExemptionAndReactsToSystemBroadcasts() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val context = ApplicationProvider.getApplicationContext<Application>()
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val pm = context.getSystemService(PowerManager::class.java)
            val shadowCm = shadowOf(cm)
            val shadowPm = shadowOf(pm)
            val activeNetwork = requireNotNull(cm.activeNetwork)

            val meteredCaps = ShadowNetworkCapabilities.newInstance()
            shadowOf(meteredCaps).apply {
                addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
            shadowCm.setNetworkCapabilities(activeNetwork, meteredCaps)
            shadowCm.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED)
            shadowPm.setIsPowerSaveMode(false)

            val policy = AndroidTileNetworkPolicy(
                context = context,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                appScope = appScope
            )

            policy.allowsInteractiveRequests.test {
                // Whitelisted (exempted) under Data Saver on metered connection stays allowed.
                assertThat(awaitItem()).isTrue()

                shadowCm.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
                @Suppress("DEPRECATION")
                context.sendBroadcast(Intent(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED))
                shadowOf(Looper.getMainLooper()).idle()
                assertThat(awaitItem()).isFalse()

                shadowCm.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED)
                @Suppress("DEPRECATION")
                context.sendBroadcast(Intent(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED))
                shadowOf(Looper.getMainLooper()).idle()
                assertThat(awaitItem()).isTrue()

                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun defaultDroppedDuringRegistrationWithoutAnEventLeavesBothDecisionsOffline() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val source = FakeSystemNetworkSource(initialSnapshot = unmeteredWifi("wifi-1"))
            val policy = policy(source, appScope)
            // Wi-Fi goes away while registering, and with no default left the callback never says so.
            source.onRegister = { source.snapshot = SystemNetworkSnapshot() }

            val received = mutableListOf<Boolean>()
            val collector = launch(dispatcher) { policy.allowsInteractiveRequests.collect { received += it } }
            runCurrent()

            assertThat(received.last()).isFalse()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE))
                .isEqualTo(TileNetworkDecision.Denied(TileNetworkDenialReason.OFFLINE))
            collector.cancel()
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun callbackDuringRegistrationIsNotOverwrittenByTheReadAfterIt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val source = FakeSystemNetworkSource(initialSnapshot = SystemNetworkSnapshot())
            val policy = policy(source, appScope)
            source.onRegister = {
                val listener = requireNotNull(source.activeListener)
                listener.onAvailable("cell-1")
                listener.onCapabilitiesChanged(
                    "cell-1",
                    ObservedNetworkCapabilities(hasInternet = true, isMetered = true)
                )
                listener.onDataSaverChanged(true)
            }

            val collector = launch(dispatcher) { policy.allowsInteractiveRequests.collect {} }
            runCurrent()

            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE))
                .isEqualTo(TileNetworkDecision.Denied(TileNetworkDenialReason.LOW_DATA_MODE))
            assertThat(policy.allowsInteractiveRequests.value).isFalse()
            collector.cancel()
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun handoffUnderDataSaverDeniesLiveIoUntilTheNewNetworkReportsWithoutSwappingTheRenderer() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val source = FakeSystemNetworkSource(
                initialSnapshot = unmeteredWifi("wifi-1").copy(isDataSaverEnabled = true)
            )
            val policy = policy(source, appScope)
            val received = mutableListOf<Boolean>()
            val collector = launch(dispatcher) { policy.allowsInteractiveRequests.collect { received += it } }
            runCurrent()
            assertThat(received).containsExactly(true)

            val listener = requireNotNull(source.activeListener)
            listener.onAvailable("cell-2")
            runCurrent()
            assertThat(received).containsExactly(true)
            val lowData = TileNetworkDecision.Denied(TileNetworkDenialReason.LOW_DATA_MODE)
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(lowData)
            assertThat(policy.awaitDecision(TileNetworkPurpose.INTERACTIVE)).isEqualTo(lowData)

            listener.onCapabilitiesChanged("cell-2", ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            runCurrent()
            assertThat(received).containsExactly(true, false).inOrder()
            assertThat(policy.decide(TileNetworkPurpose.INTERACTIVE)).isEqualTo(lowData)
            collector.cancel()
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun awaitDecisionWithNoCollectorBootstrapsOneSharedObservationAndNeverReadsOnTheCaller() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val source = FakeSystemNetworkSource(initialSnapshot = SystemNetworkSnapshot())
            val policy = policy(source, appScope)
            val readsAtConstruction = source.readsWhileUnregistered
            source.snapshot = unmeteredWifi("wifi-1")

            assertThat(policy.awaitDecision(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)
            repeat(3) {
                assertThat(policy.awaitDecision(TileNetworkPurpose.INTERACTIVE)).isEqualTo(TileNetworkDecision.Allowed)
            }
            assertThat(source.registerCount).isEqualTo(1)
            assertThat(source.snapshotReadCount - readsAtConstruction).isEqualTo(1)
            assertThat(source.readsWhileUnregistered).isEqualTo(readsAtConstruction)

            advanceTimeBy(AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS + 1L)
            runCurrent()
            assertThat(source.unregisterCount).isEqualTo(1)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun aChangeNeverReachesTheRendererAfterALaterOne() {
        val published = CopyOnWriteArrayList<TileNetworkConditions>()
        val firstPublishEntered = CountDownLatch(1)
        val releaseFirstPublish = CountDownLatch(1)
        val tracker = SystemNetworkStateTracker(publish = { conditions ->
            published += conditions
            if (published.size == 2) {
                firstPublishEntered.countDown()
                releaseFirstPublish.await()
            }
        })
        tracker.reconcile(unmeteredWifi("cell-1"))

        val capabilities = thread {
            tracker.onCapabilitiesChanged("cell-1", ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
        }
        firstPublishEntered.await()
        val dataSaver = thread { tracker.onDataSaverChanged(true) }
        while (dataSaver.state != Thread.State.BLOCKED) Thread.onSpinWait()
        releaseFirstPublish.countDown()
        capabilities.join()
        dataSaver.join()

        assertThat(published.last().isDataSaverEnabled).isTrue()
        assertThat(published.last()).isEqualTo(tracker.liveConditions())
    }

    @Test
    fun aTemporarilyUnmeteredNetworkStaysMetered() {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).apply {
            addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            addCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED)
        }

        assertThat(capabilities.toObservedCapabilities())
            .isEqualTo(ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
    }

    private fun policy(source: SystemNetworkSource, appScope: CoroutineScope) = AndroidTileNetworkPolicy(
        source = source,
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        appScope = appScope,
        stopTimeoutMillis = AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS
    )

    private fun unmeteredWifi(id: String) = SystemNetworkSnapshot(
        activeNetworkId = id,
        capabilities = ObservedNetworkCapabilities(hasInternet = true, isMetered = false)
    )

    private class FakeSystemNetworkSource(initialSnapshot: SystemNetworkSnapshot) : SystemNetworkSource {
        var snapshot: SystemNetworkSnapshot = initialSnapshot
        var onRegister: () -> Unit = {}
        var registerCount: Int = 0
            private set
        var unregisterCount: Int = 0
            private set
        var snapshotReadCount: Int = 0
            private set
        var readsWhileUnregistered: Int = 0
            private set
        var activeListener: SystemNetworkListener? = null
            private set

        override fun readSnapshot(): SystemNetworkSnapshot {
            snapshotReadCount += 1
            if (activeListener == null) readsWhileUnregistered += 1
            return snapshot
        }

        override fun register(listener: SystemNetworkListener): SystemNetworkRegistration {
            registerCount += 1
            activeListener = listener
            onRegister()
            return SystemNetworkRegistration {
                unregisterCount += 1
                if (activeListener === listener) activeListener = null
            }
        }
    }
}
