package app.openhikes.feature.offlinemaps

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * *Extra Detail*, *Elevation Data* and *Use the OpenHikes Map* when the settings store refuses a
 * write: each stays on what is stored, says so, and saves on Try Again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineMapsOptionSaveViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries
    private val austria = seededCountries.first { it.id == "AT" }

    private val repo = FakeOfflineCountryRepository(
        OfflineCountriesState(isPrepared = true, listPhase = OfflineListPhase.LOADED, offered = seededCountries)
    )
    private val settingsRepo = FakeUserSettingsRepository()

    @Test
    fun refusedExtraDetailStaysOnTheSavedValueWithItsSizesAndSavesOnTryAgain() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val sizeWithDetail = repo.state.value.byteCount(austria)

            repo.refuseOptionWrites = true
            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.includesDetail).isTrue()
            assertThat(refused.failedOptions).containsExactly(OfflineMapsOption.EXTRA_DETAIL)
            assertThat(repo.state.value.byteCount(austria)).isEqualTo(sizeWithDetail)

            repo.refuseOptionWrites = false
            viewModel.onRetryFailedOptions()
            advanceUntilIdle()
            val saved = expectMostRecentItem()
            assertThat(saved.includesDetail).isFalse()
            assertThat(saved.failedOptions).isEmpty()
            assertThat(repo.state.value.byteCount(austria)).isLessThan(sizeWithDetail)
            assertThat(repo.optionWrites).containsExactly(false, false).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refusedElevationDataStaysOnTheSavedValueAndSavesOnTryAgain() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.refuseOptionWrites = true
            viewModel.onSetIncludesElevation(false)
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.includesElevation).isTrue()
            assertThat(refused.includesDetail).isTrue()
            assertThat(refused.failedOptions).containsExactly(OfflineMapsOption.ELEVATION_DATA)

            repo.refuseOptionWrites = false
            viewModel.onRetryFailedOptions()
            advanceUntilIdle()
            val saved = expectMostRecentItem()
            assertThat(saved.includesElevation).isFalse()
            assertThat(saved.includesDetail).isTrue()
            assertThat(saved.failedOptions).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refusedUseOpenHikesMapKeepsTheOtherMapExplainsAndSwitchesOnTryAgain() = runTest {
        settingsRepo.setMapStyleId(MapStyleId.OPENFREEMAP)
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showUseOpenHikesBanner).isTrue()

            settingsRepo.nextWriteFailure = IOException("No space left on device")
            viewModel.onUseOpenHikesMap()
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.showUseOpenHikesBanner).isTrue()
            assertThat(refused.activeMapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)
            assertThat(refused.failedOptions).containsExactly(OfflineMapsOption.OPENHIKES_MAP)

            viewModel.onRetryFailedOptions()
            advanceUntilIdle()
            val switched = expectMostRecentItem()
            assertThat(switched.showUseOpenHikesBanner).isFalse()
            assertThat(switched.failedOptions).isEmpty()
            assertThat(settingsRepo.userSettings.first().mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aMapStyleChosenElsewhereAfterAFailedSwitchIsNeverUndoneByTryAgain() = runTest {
        settingsRepo.setMapStyleId(MapStyleId.OPENFREEMAP)
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            settingsRepo.nextWriteFailure = IOException("No space left on device")
            viewModel.onUseOpenHikesMap()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedOptions).containsExactly(OfflineMapsOption.OPENHIKES_MAP)

            // Map Modes picks another style: the old request has nothing left to retry.
            settingsRepo.setMapStyleId(MapStyleId.OSM_RASTER)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedOptions).isEmpty()
            viewModel.onRetryFailedOptions()
            advanceUntilIdle()
            assertThat(settingsRepo.userSettings.first().mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun eachOptionFailsAndRetriesOnItsOwnAndDismissLeavesEverythingAsStored() = runTest {
        settingsRepo.setMapStyleId(MapStyleId.OPENFREEMAP)
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.refuseOptionWrites = true
            viewModel.onSetIncludesDetail(false)
            viewModel.onSetIncludesElevation(false)
            settingsRepo.nextWriteFailure = IOException("No space left on device")
            viewModel.onUseOpenHikesMap()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedOptions).containsExactly(
                OfflineMapsOption.EXTRA_DETAIL,
                OfflineMapsOption.ELEVATION_DATA,
                OfflineMapsOption.OPENHIKES_MAP
            )

            // A newer, successful change to one option clears its failure alone.
            repo.refuseOptionWrites = false
            viewModel.onSetIncludesElevation(false)
            advanceUntilIdle()
            val oneSaved = expectMostRecentItem()
            assertThat(oneSaved.includesElevation).isFalse()
            assertThat(oneSaved.failedOptions)
                .containsExactly(OfflineMapsOption.EXTRA_DETAIL, OfflineMapsOption.OPENHIKES_MAP)

            viewModel.onDismissFailedOptions()
            advanceUntilIdle()
            val dismissed = expectMostRecentItem()
            assertThat(dismissed.failedOptions).isEmpty()
            assertThat(dismissed.includesDetail).isTrue()
            assertThat(dismissed.showUseOpenHikesBanner).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theSwitchMovesAtOnceWhileTheSizesWaitForTheWrite() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val sizeWithDetail = repo.state.value.byteCount(austria)
            val gate = CompletableDeferred<Unit>()
            repo.optionWriteGates.add(gate)
            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().includesDetail).isFalse()
            assertThat(repo.state.value.includesDetail).isTrue()
            assertThat(repo.state.value.byteCount(austria)).isEqualTo(sizeWithDetail)

            gate.complete(Unit)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().includesDetail).isFalse()
            assertThat(repo.state.value.byteCount(austria)).isLessThan(sizeWithDetail)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun twoQuickTapsDuringASlowWriteSettleOnTheSecondAndARefusalPutsTheSwitchBack() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            repo.optionWriteGates.addAll(listOf(first, second))

            // Each tap asks for the opposite of what the switch shows.
            viewModel.onSetIncludesDetail(!expectMostRecentItem().includesDetail)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().includesDetail).isFalse()
            viewModel.onSetIncludesDetail(!viewModel.uiState.value.includesDetail)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().includesDetail).isTrue()

            first.complete(Unit)
            advanceUntilIdle()
            // The first write landed; the switch keeps showing the second tap until it does too.
            assertThat(repo.state.value.includesDetail).isFalse()
            assertThat(expectMostRecentItem().includesDetail).isTrue()

            second.complete(Unit)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().includesDetail).isTrue()
            assertThat(repo.state.value.includesDetail).isTrue()
            assertThat(repo.optionWrites).containsExactly(false, true).inOrder()

            val refused = CompletableDeferred<Unit>()
            repo.optionWriteGates.add(refused)
            repo.refuseOptionWrites = true
            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().includesDetail).isFalse()
            refused.complete(Unit)
            advanceUntilIdle()
            val putBack = expectMostRecentItem()
            assertThat(putBack.includesDetail).isTrue()
            assertThat(putBack.failedOptions).containsExactly(OfflineMapsOption.EXTRA_DETAIL)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anOlderRefusedWriteOvertakenByANewerTapRaisesNoFailure() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            repo.optionWriteGates.addAll(listOf(first, second))

            // Two quick requests for the same value, the older one refused once the newer is queued.
            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()
            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()

            repo.refuseOptionWrites = true
            first.complete(Unit)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedOptions).isEmpty()

            repo.refuseOptionWrites = false
            second.complete(Unit)
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.includesDetail).isFalse()
            assertThat(settled.failedOptions).isEmpty()
            assertThat(repo.optionWrites).containsExactly(false, false).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aNewerFailureIsShownEvenWhenAnOlderWriteSucceeded() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            repo.optionWriteGates.addAll(listOf(first, second))
            viewModel.onSetIncludesElevation(false)
            advanceUntilIdle()
            viewModel.onSetIncludesElevation(true)
            advanceUntilIdle()

            first.complete(Unit)
            advanceUntilIdle()
            assertThat(repo.state.value.includesElevation).isFalse()
            assertThat(expectMostRecentItem().includesElevation).isTrue()

            repo.refuseOptionWrites = true
            second.complete(Unit)
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.includesElevation).isFalse()
            assertThat(settled.failedOptions).containsExactly(OfflineMapsOption.ELEVATION_DATA)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aChangeStillBeingWrittenWhenTheScreenClosesIsStored() = runTest {
        val viewModel = createViewModel()
        val store = ViewModelStore().apply { put("offline", viewModel) }
        val gate = CompletableDeferred<Unit>()
        repo.optionWriteGates.add(gate)
        viewModel.onSetIncludesDetail(false)
        viewModel.onSetIncludesElevation(false)
        advanceUntilIdle()

        store.clear()
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(repo.state.value.includesDetail).isFalse()
        assertThat(repo.state.value.includesElevation).isFalse()
    }

    private fun createViewModel(): OfflineMapsViewModel = OfflineMapsViewModel(
        overMap = false,
        offlineCountryRepository = repo,
        userSettingsRepository = settingsRepo,
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        mapProviderKeys = MapProviderKeys.Empty,
        proEntitlementRepository = FakeProEntitlementRepository(),
        locationFeed = FakeLocationFeed(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher)
    )
}
