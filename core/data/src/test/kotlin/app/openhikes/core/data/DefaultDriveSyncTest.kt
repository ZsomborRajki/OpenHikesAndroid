package app.openhikes.core.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.sync.DriveAccessDeniedException
import app.openhikes.core.common.sync.DriveConfigurationException
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveStorageFullException
import app.openhikes.core.common.sync.DriveUnavailableException
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.DriveSyncStatus
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.testing.FakeDriveConnectionStore
import app.openhikes.core.testing.FakeDriveFiles
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeDriveAuthorization
import app.openhikes.core.testing.android.FakeTileNetworkPolicy
import com.google.common.truth.Truth.assertThat
import dagger.Lazy
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultDriveSyncTest {
    private val store = FakeDriveConnectionStore()
    private val auth = FakeDriveAuthorization()
    private val files = FakeDriveFiles()
    private val network = FakeTileNetworkPolicy()
    private val clock = TestClock()
    private val launch = LaunchConfigHolder(LaunchConfig.Production)
    private val saved = DriveConnection(files.account, "my-device")
    private val passes = mutableListOf<DriveConnection>()
    private var sessions = 0

    @Test
    fun noAccessOnFirstLaunchOrOnATestLaunchWithARealPreference() = runTest {
        val sync = service()
        sync.onAppForegrounded()
        runCurrent()
        assertThat(store.reads).isEqualTo(1)
        assertThat(sessions).isEqualTo(0)
        store.connection = saved
        launch.mergeWith { it.copy(isUiTesting = true) }
        sync.onAppForegrounded()
        runCurrent()
        assertThat(store.reads).isEqualTo(1)
        assertThat(sessions).isEqualTo(0)
        assertThat(sync.state.value).isEqualTo(DriveSyncState())
    }

    @Test
    fun oneTapGrantsAccessAndEveryLaterLaunchSyncsSilentlyEvenWithANewProcess() = runTest {
        val sync = service()
        val request = prompt()
        auth.requestGrant = { DriveGrant.Consent(request) }
        sync.connect()
        sync.connect()
        runCurrent()
        assertThat(sync.consent.value).isEqualTo(request)
        assertThat(sync.takeConsent(request)).isTrue()
        assertThat(sync.takeConsent(request)).isFalse()
        assertThat(sync.consent.value).isNull()
        sync.onAppForegrounded()
        val reply = Intent()
        sync.answerConsent(reply)
        runCurrent()
        assertThat(auth.replies).containsExactly(reply)
        assertThat(auth.requests).containsExactly(null)
        val linked = checkNotNull(store.connection)
        assertThat(linked.account).isEqualTo(files.account)
        assertThat(linked.replica).isNotEmpty()
        assertThat(linked.lastSyncedMillis).isEqualTo(clock.nowEpochMillis())
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
        auth.requestGrant = { DriveGrant.Access("silent") }
        val fresh = service()
        repeat(2) {
            fresh.onAppForegrounded()
            runCurrent()
        }
        assertThat(fresh.consent.value).isNull()
        assertThat(auth.requests).containsExactly(null, files.account.email, files.account.email).inOrder()
        assertThat(passes.map { it.replica }).containsExactly(linked.replica, linked.replica, linked.replica)
        assertThat(fresh.state.value.lastSyncedMillis).isEqualTo(clock.nowEpochMillis())
    }

    @Test
    fun leavingBeforeOrDuringConsentNeverConnectsOrLeavesALaunchBlocked() = runTest {
        val sync = service()
        val request = prompt()
        val response = CompletableDeferred<DriveGrant.Consent<PendingIntent>>()
        auth.requestGrant = { response.await() }
        sync.connect()
        runCurrent()
        sync.answerConsent(null)
        response.complete(DriveGrant.Consent(request))
        runCurrent()
        assertThat(sync.consent.value).isNull()
        assertThat(sync.state.value).isEqualTo(DriveSyncState())
        sync.connect()
        runCurrent()
        assertThat(sync.takeConsent(request)).isTrue()
        sync.answerConsent(null)
        runCurrent()
        assertThat(sync.state.value).isEqualTo(DriveSyncState())
        assertThat(store.connection).isNull()
        assertThat(passes).isEmpty()
    }

    @Test
    fun revokedGrantAndMissingPlayServicesNeverPromptAtLaunch() = runTest {
        val sync = service()
        store.connection = saved
        auth.requestGrant = { DriveGrant.Consent(prompt()) }
        sync.onAppForegrounded()
        runCurrent()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RECONNECT)
        assertThat(sync.consent.value).isNull()
        auth.requestGrant = { throw DriveUnavailableException() }
        sync.onAppForegrounded()
        runCurrent()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.UNAVAILABLE)
        assertThat(sync.consent.value).isNull()
        assertThat(passes).isEmpty()
    }

    @Test
    fun anUnregisteredBuildIsDistinguishedFromAnOfflinePhone() = runTest {
        val sync = service()
        auth.requestGrant = { throw DriveConfigurationException() }
        sync.connect()
        runCurrent()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.NOT_CONFIGURED)
        assertThat(store.connection).isNull()
        assertThat(passes).isEmpty()
    }

    @Test
    fun changedAccountIdWithTheSameEmailNeverSeesTheLibrary() = runTest {
        val sync = service()
        store.connection = saved
        files.account = saved.account.copy(id = "different")
        sync.onAppForegrounded()
        runCurrent()
        assertThat(store.connection).isEqualTo(saved)
        assertThat(passes).isEmpty()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RECONNECT)
        assertThat(sync.consent.value).isNull()
    }

    @Test
    fun refreshesExpiredTokenOnceAndOnlyForTheChosenAccount() = runTest {
        val sync = service()
        store.connection = saved
        files.beforeList = { if (files.lists == 1) throw DriveAccessDeniedException() }
        sync.onAppForegrounded()
        runCurrent()
        assertThat(files.lists).isEqualTo(2)
        assertThat(auth.invalidations).containsExactly("from-cache")
        assertThat(auth.requests).containsExactly(saved.account.email, saved.account.email)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
        files.beforeList = { throw DriveAccessDeniedException() }
        sync.onAppForegrounded()
        runCurrent()
        assertThat(files.lists).isEqualTo(4)
        assertThat(auth.invalidations).hasSize(2)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RECONNECT)
    }

    @Test
    fun temporaryStorageAndOfflineLaunchNeverAskForAccess() = runTest {
        store.connection = saved
        val temporary = service(LibraryStorage { LibraryStorageState.TEMPORARY })
        temporary.onAppForegrounded()
        runCurrent()
        assertThat(temporary.state.value.status).isEqualTo(DriveSyncStatus.LIBRARY_UNAVAILABLE)
        network.setConditions(TileNetworkConditions(isOnline = false))
        val sync = service()
        sync.onAppForegrounded()
        runCurrent()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RETRY)
        assertThat(auth.requests).isEmpty()
        assertThat(passes).isEmpty()
        assertThat(store.connection).isEqualTo(saved)
    }

    @Test
    fun aFailedFirstTransferIsRetriedOnLaunchWithoutAnotherTap() = runTest {
        val sync = service()
        files.beforeList = { throw IOException() }
        sync.connect()
        runCurrent()
        assertThat(store.connection?.account).isEqualTo(files.account)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RETRY)
        assertThat(sync.state.value.lastSyncedMillis).isNull()
        files.beforeList = {}
        sync.onAppForegrounded()
        runCurrent()
        assertThat(auth.requests).containsExactly(null, files.account.email).inOrder()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
    }

    @Test
    fun aFullDriveIsNamedUntilAPassGetsThrough() = runTest {
        val sync = service()
        store.connection = saved
        files.beforeList = { throw DriveStorageFullException() }
        sync.onAppForegrounded()
        runCurrent()
        assertThat(sync.state.value).isEqualTo(DriveSyncState(saved.account, DriveSyncStatus.STORAGE_FULL))
        assertThat(store.connection).isEqualTo(saved)
        files.beforeList = {}
        sync.onAppForegrounded()
        runCurrent()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
    }

    @Test
    fun disconnectCancelsInFlightWorkAndStopsAllFutureLaunchesWithoutRemovingFiles() = runTest {
        val sync = service()
        store.connection = saved
        var cancelled = false
        files.beforeList = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        sync.onAppForegrounded()
        runCurrent()
        sync.onAppForegrounded()
        sync.disconnect()
        sync.onAppForegrounded()
        runCurrent()
        assertThat(cancelled).isTrue()
        assertThat(store.connection).isNull()
        assertThat(sync.state.value).isEqualTo(DriveSyncState())
        sync.onAppForegrounded()
        runCurrent()
        assertThat(files.lists).isEqualTo(1)
        assertThat(files.removals).isEmpty()
    }

    @Test
    fun failedDisconnectIsVisibleAndDoesNotSilentlyRestartSync() = runTest {
        val sync = service()
        store.connection = saved
        sync.onAppForegrounded()
        runCurrent()
        store.failWrite = true
        sync.disconnect()
        runCurrent()
        sync.onAppForegrounded()
        runCurrent()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.DISCONNECT_FAILED)
        assertThat(passes).hasSize(1)
        store.failWrite = false
        sync.disconnect()
        runCurrent()
        assertThat(store.connection).isNull()
    }

    @Test
    fun dataSaverTurningOnDuringConsentHoldsAllDriveTransfers() = runTest {
        val sync = service()
        val request = prompt()
        auth.requestGrant = { DriveGrant.Consent(request) }
        sync.connect()
        runCurrent()
        assertThat(sync.takeConsent(request)).isTrue()

        network.setConditions(TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true))
        sync.answerConsent(Intent())
        runCurrent()

        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RETRY)
        assertThat(store.connection).isNull()
        assertThat(passes).isEmpty()
        assertThat(files.lists).isEqualTo(0)
    }

    @Test
    fun dataSaverCancelsABlockedTransferAndKeepsTheLastSyncTime() = runTest {
        val sync = service()
        store.connection = saved
        var cancelled = false
        files.beforeList = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        sync.onAppForegrounded()
        runCurrent()
        assertThat(files.lists).isEqualTo(1)

        network.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        runCurrent()

        assertThat(cancelled).isTrue()
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RETRY)
        assertThat(store.connection).isEqualTo(saved)
    }

    private fun prompt(): PendingIntent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return PendingIntent.getActivity(
            context,
            0,
            Intent().setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun TestScope.service(library: LibraryStorage = LibraryStorage.Durable): DriveSync {
        val runner = DriveReconciler { connection, access ->
            passes += connection
            files.list(access)
        }
        return DefaultDriveSync(
            store,
            Lazy {
                sessions++
                DriveServices(auth, files, Lazy { runner }, network, library)
            },
            launch,
            clock,
            backgroundScope,
            StandardTestDispatcher(testScheduler)
        )
    }
}
