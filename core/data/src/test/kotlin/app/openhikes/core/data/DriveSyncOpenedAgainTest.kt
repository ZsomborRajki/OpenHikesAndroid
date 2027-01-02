package app.openhikes.core.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.sync.DriveAccessDeniedException
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.DriveSyncStatus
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The hiker leaves during a sync, Android freezes it, and they open OpenHikes again before it ends. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DriveSyncOpenedAgainTest {
    private val store = FakeDriveConnectionStore()
    private val auth = FakeDriveAuthorization()
    private val files = FakeDriveFiles()
    private val saved = DriveConnection(files.account, "my-device")

    /** One for each pass, which waits in its listing until the test completes it. */
    private val passes = mutableListOf<CompletableDeferred<Unit>>()

    @Test
    fun aPassThatDiedWhileFrozenIsFollowedByOneThatSyncsWithoutShowingAnError() = runTest {
        val sync = stalled()
        val shown = mutableListOf<DriveSyncStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sync.state.collect { shown += it.status }
        }
        sync.onAppBackgrounded()
        repeat(3) { sync.onAppForegrounded() }
        end(IOException())
        assertThat(passes).hasSize(2)
        end()
        assertThat(passes).hasSize(2)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
        assertThat(shown).doesNotContain(DriveSyncStatus.RETRY)
    }

    @Test
    fun aLaunchDuringAPassThatSucceedsIsSyncedForAsWell() = runTest {
        val sync = stalled()
        sync.onAppForegrounded()
        end()
        assertThat(passes).hasSize(2)
        end()
        assertThat(passes).hasSize(2)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
    }

    @Test
    fun failingPassesEndWithTheErrorAndTheNextLaunchStartsASingleOne() = runTest {
        val sync = stalled()
        sync.onAppForegrounded()
        end(IOException())
        end(IOException())
        assertThat(passes).hasSize(2)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RETRY)
        sync.onAppForegrounded()
        runCurrent()
        end()
        assertThat(passes).hasSize(3)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
    }

    @Test
    fun noPassStartsOnceTheAppIsLeftAgain() = runTest {
        val sync = stalled()
        sync.onAppForegrounded()
        sync.onAppBackgrounded()
        end(IOException())
        assertThat(passes).hasSize(1)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RETRY)
    }

    @Test
    fun disconnectDropsTheLaunchForGood() = runTest {
        val sync = stalled()
        sync.onAppForegrounded()
        sync.disconnect()
        sync.onAppForegrounded()
        runCurrent()
        assertThat(passes).hasSize(1)
        assertThat(store.connection).isNull()
        assertThat(sync.state.value).isEqualTo(DriveSyncState())
        sync.connect()
        runCurrent()
        end()
        assertThat(passes).hasSize(2)
    }

    @Test
    fun refusedAccessIsNotAskedForAgain() = runTest {
        val sync = stalled()
        auth.requestGrant = { DriveGrant.Consent(prompt()) }
        sync.onAppForegrounded()
        end(DriveAccessDeniedException())
        assertThat(passes).hasSize(1)
        assertThat(auth.requests).hasSize(2)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RECONNECT)
        assertThat(sync.consent.value).isNull()
    }

    @Test
    fun aDeclinedGoogleScreenIsNotFollowedByAnotherPass() = runTest {
        store.connection = saved
        val sync = service()
        val asked = CompletableDeferred<Unit>()
        val request = prompt()
        auth.requestGrant = {
            asked.await()
            DriveGrant.Consent(request)
        }
        sync.connect()
        runCurrent()
        sync.onAppForegrounded()
        asked.complete(Unit)
        runCurrent()
        assertThat(sync.takeConsent(request)).isTrue()
        sync.answerConsent(null)
        runCurrent()
        assertThat(auth.requests).hasSize(1)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RECONNECT)
    }

    @Test
    fun anotherAccountAfterTheFirstPassIsNeverSyncedWith() = runTest {
        val sync = stalled()
        sync.onAppForegrounded()
        files.account = files.account.copy(id = "somebody-else")
        end()
        assertThat(passes).hasSize(1)
        assertThat(store.connection?.account).isEqualTo(saved.account)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.RECONNECT)
    }

    /** The app is left at the very moment the pass ends, before the end was noticed. */
    @Test
    fun leavingAsThePassEndsStartsNothingNew() = runTest {
        val sync = stalled()
        sync.onAppForegrounded()
        passes.last().complete(Unit)
        sync.onAppBackgrounded()
        runCurrent()
        assertThat(passes).hasSize(1)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
        sync.onAppForegrounded()
        runCurrent()
        assertThat(passes).hasSize(2)
    }

    @Test
    fun aFirstConnectionThatFailedIsLeftForTheHikersTap() = runTest {
        val sync = service()
        val grant = CompletableDeferred<Unit>()
        auth.requestGrant = {
            grant.await()
            throw IOException()
        }
        sync.connect()
        runCurrent()
        sync.onAppForegrounded()
        grant.complete(Unit)
        runCurrent()
        assertThat(auth.requests).hasSize(1)
        assertThat(sync.state.value).isEqualTo(DriveSyncState(status = DriveSyncStatus.RETRY))
    }

    @Test
    fun comingBackFromGooglesScreenIsNotAnotherLaunch() = runTest {
        val sync = service()
        val request = prompt()
        auth.requestGrant = { DriveGrant.Consent(request) }
        sync.connect()
        runCurrent()
        assertThat(sync.takeConsent(request)).isTrue()
        sync.onAppBackgrounded()
        sync.onAppForegrounded()
        sync.answerConsent(Intent())
        runCurrent()
        end()
        assertThat(passes).hasSize(1)
        assertThat(sync.state.value.status).isEqualTo(DriveSyncStatus.SYNCED)
    }

    private fun TestScope.stalled(): DriveSync {
        store.connection = saved
        return service().also {
            it.onAppForegrounded()
            runCurrent()
            assertThat(passes).hasSize(1)
        }
    }

    private fun TestScope.end(failure: IOException? = null) {
        if (failure == null) passes.last().complete(Unit) else passes.last().completeExceptionally(failure)
        runCurrent()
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

    private fun TestScope.service(): DriveSync {
        files.beforeList = { CompletableDeferred<Unit>().also { passes += it }.await() }
        val runner = DriveReconciler { _, access -> files.list(access) }
        return DefaultDriveSync(
            store,
            Lazy {
                DriveServices(auth, files, Lazy { runner }, FakeTileNetworkPolicy(), LibraryStorage.Durable)
            },
            LaunchConfigHolder(LaunchConfig.Production),
            TestClock(),
            backgroundScope,
            StandardTestDispatcher(testScheduler)
        )
    }
}
