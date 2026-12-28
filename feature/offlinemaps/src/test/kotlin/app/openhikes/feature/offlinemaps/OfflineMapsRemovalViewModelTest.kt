package app.openhikes.feature.offlinemaps

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryExtra
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.model.OfflineRemovalKind
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * *Cancel Download*, *Delete* and *Remove Extra Detail* when the list on disk cannot be written:
 * the screen names the area and what is still there, keeps saying so only while it is true, and
 * tries again on Try Again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineMapsRemovalViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries
    private val austria = seededCountries.first { it.id == "AT" }
    private val germany = seededCountries.first { it.id == "DE" }

    private val repo = FakeOfflineCountryRepository(
        OfflineCountriesState(
            isPrepared = true,
            listPhase = OfflineListPhase.LOADED,
            offered = seededCountries,
            installed = mapOf("AT" to record(austria)),
            downloads = mapOf("DE" to download(germany))
        )
    )
    private val settingsRepo = FakeUserSettingsRepository()

    @Test
    fun refusedDeleteNamesTheAreaStillOnTheDeviceAndTryAgainDeletesIt() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.refuseRemovals = true
            viewModel.onDelete("AT")
            advanceUntilIdle()

            val refused = expectMostRecentItem()
            assertThat(refused.installed.keys).containsExactly("AT")
            assertThat(refused.failedRemovals).containsExactly(
                OfflineRemovalNotice(kind = OfflineRemovalKind.DELETE_COUNTRY, countryName = austria.fullName())
            )

            repo.refuseRemovals = false
            viewModel.onRetryFailedRemovals()
            advanceUntilIdle()
            val deleted = expectMostRecentItem()
            assertThat(deleted.installed).isEmpty()
            assertThat(deleted.failedRemovals).isEmpty()
            assertThat(repo.retriedRemovals.single().kind).isEqualTo(OfflineRemovalKind.DELETE_COUNTRY)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun cancelClearsAnUnfinishedFirstDownloadEvenWithoutACatalog() = runTest {
        repo.setState(repo.state.value.copy(offered = emptyList(), installed = emptyMap()))
        repo.failNextRefresh = true
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val offline = expectMostRecentItem()
            assertThat(offline.showsCountriesList).isTrue()
            assertThat(offline.unfinished.map { it.country }).containsExactly(germany)

            viewModel.onCancel(offline.unfinished.single().country.id)
            advanceUntilIdle()
            val cancelled = expectMostRecentItem()
            assertThat(repo.cancelledIds).containsExactly("DE")
            assertThat(cancelled.downloads).isEmpty()
            assertThat(cancelled.hasAnyEntries).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refusedCancelSaysWhetherTheDownloadGoesOnAndIsDroppedOnceItHasFinished() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.refuseRemovals = true
            viewModel.onCancel("DE")
            advanceUntilIdle()
            val running = expectMostRecentItem()
            assertThat(running.downloads.keys).containsExactly("DE")
            assertThat(running.failedRemovals.single().downloadGoesOn).isTrue()

            // The download stops by itself: the notice no longer says it goes on.
            repo.setState(
                repo.state.value.copy(
                    downloads = mapOf(
                        "DE" to download(germany).copy(
                            phase = OfflineDownloadPhase.FAILED,
                            failure = OfflineDownloadFailure.CONNECTION
                        )
                    )
                )
            )
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedRemovals.single().downloadGoesOn).isFalse()

            // Retried elsewhere and finished: nothing is left to cancel, so nothing is left to say.
            val finished = repo.state.value
            repo.setState(
                finished.copy(
                    downloads = emptyMap(),
                    installed =
                    finished.installed + ("DE" to record(germany))
                )
            )
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedRemovals).isEmpty()

            viewModel.onRetryFailedRemovals()
            advanceUntilIdle()
            assertThat(repo.retriedRemovals).isEmpty()
            assertThat(repo.state.value.installed.keys).containsExactly("AT", "DE")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refusedRemovalOfExtraDetailIsDroppedOnceExtraDetailIsSwitchedBackOn() = runTest {
        repo.setState(repo.state.value.copy(includesDetail = false))
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.refuseRemovals = true
            viewModel.onTrim("AT")
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.failedRemovals.single().extras).containsExactly(OfflineCountryExtra.DETAIL)
            assertThat(refused.removals.keys).containsExactly("AT")

            viewModel.onSetIncludesDetail(true)
            advanceUntilIdle()
            val switchedOn = expectMostRecentItem()
            assertThat(switchedOn.failedRemovals).isEmpty()
            assertThat(switchedOn.installed.getValue("AT").hasDetail).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun failuresAtOnceShareOneNoticeAndTryAgainKeepsOnlyThoseThatFailAgain() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.refuseRemovals = true
            repo.refuseOptionWrites = true
            viewModel.onCancel("DE")
            viewModel.onDelete("AT")
            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.failedOptions).containsExactly(OfflineMapsOption.EXTRA_DETAIL)
            assertThat(refused.failedRemovals.map { it.kind })
                .containsExactly(OfflineRemovalKind.CANCEL_DOWNLOAD, OfflineRemovalKind.DELETE_COUNTRY)
                .inOrder()

            // Still refused: both come back, once each.
            viewModel.onRetryFailedRemovals()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedRemovals.map { it.kind })
                .containsExactly(OfflineRemovalKind.CANCEL_DOWNLOAD, OfflineRemovalKind.DELETE_COUNTRY)
                .inOrder()

            // Germany's download is canceled elsewhere meanwhile; the delete now works.
            repo.setState(repo.state.value.copy(downloads = emptyMap()))
            repo.refuseRemovals = false
            viewModel.onRetryFailedRemovals()
            advanceUntilIdle()
            val retried = expectMostRecentItem()
            assertThat(retried.failedRemovals).isEmpty()
            assertThat(retried.installed).isEmpty()
            assertThat(retried.failedOptions).containsExactly(OfflineMapsOption.EXTRA_DETAIL)

            viewModel.onDismissFailedOptions()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedOptions).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun dismissHidesTheNoticeAndChangesNothing() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.refuseRemovals = true
            viewModel.onDelete("AT")
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedRemovals).hasSize(1)

            viewModel.onDismissFailedRemovals()
            advanceUntilIdle()
            val dismissed = expectMostRecentItem()
            assertThat(dismissed.failedRemovals).isEmpty()
            assertThat(dismissed.installed.keys).containsExactly("AT")
            assertThat(repo.retriedRemovals).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aRemovalStillRunningWhenTheScreenClosesIsDone() = runTest {
        val viewModel = createViewModel()
        val store = ViewModelStore().apply { put("offline", viewModel) }
        val gate = CompletableDeferred<Unit>()
        repo.removalGates.add(gate)
        viewModel.onDelete("AT")
        advanceUntilIdle()

        store.clear()
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(repo.state.value.installed).isEmpty()
    }

    private fun record(country: OfflineCountry) = InstalledCountryRecord(
        country = country,
        installedAtEpochMillis = 1L,
        hasDetail = true,
        hasElevation = false
    )

    private fun download(country: OfflineCountry) = OfflineCountryDownload(
        country = country,
        roles = country.files.map { it.role },
        phase = OfflineDownloadPhase.DOWNLOADING
    )

    private fun createViewModel(): OfflineMapsViewModel = OfflineMapsViewModel(
        overMap = false,
        offlineCountryRepository = repo,
        userSettingsRepository = settingsRepo,
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        locationFeed = FakeLocationFeed(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher)
    )
}
