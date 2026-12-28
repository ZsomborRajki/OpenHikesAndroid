package app.openhikes.feature.offlinemaps

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountryExtra
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.model.OfflineDirectoryItem
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.haptics.InteractionHaptic
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineMapsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries

    @Test
    fun loadsSeededCatalogClaimsMapOutlinesFramesSelectionAndHandlesMapTap() = runTest {
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(isPrepared = true, listPhase = OfflineListPhase.LOADED, offered = seededCountries)
        )
        val settingsRepo = FakeUserSettingsRepository()
        val coordinator = MapClaimCoordinator()
        val locationFeed = FakeLocationFeed().apply {
            lastKnownCoordinateOverride = TestFixtures.TRAILHEAD
            // Sorting by distance happens on the phone, so a position that stays there will do.
            lastKnownIsKeptOnPhone = true
        }
        val viewModel = createViewModel(
            overMap = true,
            repo = repo,
            coordinator = coordinator,
            settingsRepo = settingsRepo,
            locationFeed = locationFeed
        )
        val store = ViewModelStore().apply { put("offline", viewModel) }

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.sort).isEqualTo(OfflineCountrySort.NEAREST)
            assertThat(loaded.availableSorts).containsExactly(
                OfflineCountrySort.NEAREST,
                OfflineCountrySort.NAME,
                OfflineCountrySort.LARGEST
            ).inOrder()
            assertThat(coordinator.activeClaim.value?.countryOutlines).hasSize(10)

            // Selecting Austria frames the map camera to Austria's outline.
            viewModel.onSelectCountry("AT")
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCountryId).isEqualTo("AT")
            assertThat(coordinator.pendingCameraCommand.value).isInstanceOf(MapCameraCommand.FitBounds::class.java)

            // Active search hiding Colorado is cleared and US group expands when tapping Colorado on the map.
            viewModel.onSearchQueryChange("Austria")
            advanceUntilIdle()
            assertThat(expectMostRecentItem().searchResults.map { it.country.id }).containsExactly("AT")

            viewModel.countryHaptics.test {
                coordinator.dispatchMapTap(GeoCoordinate(latitude = 0.0, longitude = 0.0))
                advanceUntilIdle()
                expectNoEvents()

                coordinator.dispatchMapTap(GeoCoordinate(latitude = 39.0, longitude = -105.5))
                advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
            }
            val afterTap = expectMostRecentItem()
            assertThat(afterTap.selectedCountryId).isEqualTo("US-CO")
            assertThat(afterTap.searchQuery).isEmpty()
            assertThat(afterTap.expandedGroups).contains("US")

            // Switching to non-OpenHikes map reveals banner, and clicking banner switches back.
            settingsRepo.setMapStyleId(MapStyleId.OPENFREEMAP)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showUseOpenHikesBanner).isTrue()

            viewModel.onUseOpenHikesMap()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showUseOpenHikesBanner).isFalse()

            cancelAndIgnoreRemainingEvents()
        }

        store.clear()
        assertThat(coordinator.activeClaim.value).isNull()
    }

    @Test
    fun darkAndTerrainOpenHikesStylesHideUseOpenHikesBanner() = runTest {
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(isPrepared = true, offered = seededCountries)
        )
        val settingsRepo = FakeUserSettingsRepository()
        val viewModel = createViewModel(overMap = true, repo = repo, settingsRepo = settingsRepo)

        viewModel.uiState.test {
            for (styleId in listOf(
                MapStyleId.OPENHIKES_DARK,
                MapStyleId.OPENHIKES_TERRAIN,
                MapStyleId.OPENHIKES_TERRAIN_DARK
            )) {
                settingsRepo.setMapStyleId(styleId)
                advanceUntilIdle()
                assertThat(expectMostRecentItem().showUseOpenHikesBanner).isFalse()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun elevationAndDetailSwitchesSurfaceOffersAndApplyOnlyOnExtendOrTrim() = runTest {
        val slovenia = sloveniaWithElevation()
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(
                isPrepared = true,
                listPhase = OfflineListPhase.LOADED,
                offered = listOf(slovenia),
                installed = mapOf(
                    "SI" to app.openhikes.core.model.InstalledCountryRecord(
                        country = slovenia,
                        installedAtEpochMillis = 1_000L,
                        hasDetail = true,
                        hasElevation = false
                    )
                )
            )
        )
        val viewModel = createViewModel(overMap = false, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val initial = expectMostRecentItem()
            assertThat(initial.includesElevation).isTrue()
            assertThat(initial.additions["SI"]?.extras)
                .containsExactly(app.openhikes.core.model.OfflineCountryExtra.ELEVATION)
            assertThat(initial.removals).isEmpty()

            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()
            val afterDetailOff = expectMostRecentItem()
            assertThat(afterDetailOff.installed["SI"]?.hasDetail).isTrue()
            assertThat(afterDetailOff.removals["SI"]?.extras)
                .containsExactly(app.openhikes.core.model.OfflineCountryExtra.DETAIL)

            viewModel.onTrim("SI")
            advanceUntilIdle()
            assertThat(repo.trimmedIds).containsExactly("SI")
            assertThat(expectMostRecentItem().installed["SI"]?.hasDetail).isFalse()

            viewModel.onSetIncludesElevation(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().additions).isEmpty()

            viewModel.onSetIncludesElevation(true)
            viewModel.onExtend("SI")
            advanceUntilIdle()
            val afterExtend = expectMostRecentItem()
            assertThat(repo.extendedIds).containsExactly("SI")
            assertThat(afterExtend.downloads["SI"]?.roles)
                .containsExactly(app.openhikes.core.model.OfflineFileRole.ELEVATION)
            assertThat(afterExtend.additions).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun openingOfflineMapsFromSettingsRetiresOfflineMapsTip() = runTest {
        val tipsRepo = FakeFirstRunTipsRepository(initialEnabled = true)
        assertThat(tipsRepo.state.value.isDue(FirstRunTip.OFFLINE_MAPS)).isTrue()

        createViewModel(
            overMap = false,
            repo = FakeOfflineCountryRepository(OfflineCountriesState(isPrepared = true, offered = seededCountries)),
            tipsRepo = tipsRepo
        )

        assertThat(tipsRepo.usedTips).contains(FirstRunTip.OFFLINE_MAPS)
        assertThat(tipsRepo.state.value.isDue(FirstRunTip.OFFLINE_MAPS)).isFalse()
    }

    @Test
    fun failedRefreshWithInstalledCountryKeepsMapUsableAndRecoversOnRetry() = runTest {
        val sloveniaInstalled = seededCountries.first { it.id == "SI" }
        val sloveniaUpdated = sloveniaInstalled.copy(build = "20261201")
        val austria = seededCountries.first { it.id == "AT" }
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(
                isPrepared = true,
                offered = emptyList(),
                installed = mapOf(
                    "SI" to InstalledCountryRecord(
                        country = sloveniaInstalled,
                        installedAtEpochMillis = 1_000L,
                        hasDetail = true,
                        hasElevation = false
                    )
                )
            )
        ).apply {
            failNextRefresh = true
        }
        val coordinator = MapClaimCoordinator()
        val viewModel = createViewModel(overMap = true, repo = repo, coordinator = coordinator)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertThat(repo.refreshCount).isEqualTo(1)
            assertThat(failed.listPhase).isEqualTo(OfflineListPhase.FAILED)
            assertThat(failed.showCatalogRefreshFailure).isTrue()
            assertThat(failed.downloaded.map { it.country.id }).containsExactly("SI")
            assertThat(failed.sections).isEmpty()
            assertThat(coordinator.activeClaim.value?.countryOutlines?.map { it.countryId }).containsExactly("SI")

            // Installed country remains usable while catalog refresh is failed.
            viewModel.onSelectCountry("SI")
            viewModel.onSetIncludesDetail(false)
            advanceUntilIdle()
            val usableWhileFailed = expectMostRecentItem()
            assertThat(usableWhileFailed.selectedCountryId).isEqualTo("SI")
            assertThat(usableWhileFailed.removals["SI"]?.extras).containsExactly(OfflineCountryExtra.DETAIL)
            assertThat(coordinator.pendingCameraCommand.value).isInstanceOf(MapCameraCommand.FitBounds::class.java)

            // Restoring connection and retrying loads new countries and updates and clears the banner.
            repo.failNextRefresh = false
            repo.nextCatalogRefreshOverride = listOf(sloveniaUpdated, austria)
            viewModel.onRefresh()
            advanceUntilIdle()
            val recovered = expectMostRecentItem()
            assertThat(repo.refreshCount).isEqualTo(2)
            assertThat(recovered.listPhase).isEqualTo(OfflineListPhase.LOADED)
            assertThat(recovered.showCatalogRefreshFailure).isFalse()
            assertThat(recovered.downloaded.single().country.build).isEqualTo(sloveniaUpdated.build)
            val sectionCountryIds = recovered.sections
                .flatMap { it.items }
                .filterIsInstance<OfflineDirectoryItem.CountryItem>()
                .map { it.entry.country.id }
            assertThat(sectionCountryIds).containsExactly("AT")
            assertThat(coordinator.activeClaim.value?.countryOutlines?.map { it.countryId })
                .containsExactly("SI", "AT")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun failedRefreshWithCachedCatalogOnlyExposesRefreshFailureAndClearsOnRetry() = runTest {
        val austria = seededCountries.first { it.id == "AT" }
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(
                isPrepared = true,
                offered = listOf(austria)
            )
        ).apply {
            failNextRefresh = true
        }
        val viewModel = createViewModel(overMap = false, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertThat(failed.listPhase).isEqualTo(OfflineListPhase.FAILED)
            assertThat(failed.showCatalogRefreshFailure).isTrue()
            val cachedIds = failed.sections
                .flatMap { it.items }
                .filterIsInstance<OfflineDirectoryItem.CountryItem>()
                .map { it.entry.country.id }
            assertThat(cachedIds).containsExactly("AT")

            repo.failNextRefresh = false
            repo.nextCatalogRefreshOverride = seededCountries
            viewModel.onRefresh()
            advanceUntilIdle()
            val recovered = expectMostRecentItem()
            assertThat(repo.refreshCount).isEqualTo(2)
            assertThat(recovered.listPhase).isEqualTo(OfflineListPhase.LOADED)
            assertThat(recovered.showCatalogRefreshFailure).isFalse()
            assertThat(recovered.sections.size).isGreaterThan(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun retryKeepsFailureBannerVisibleWhileInFlightAndIgnoresDuplicateTaps() = runTest {
        val slovenia = seededCountries.first { it.id == "SI" }
        val baseRepo = FakeOfflineCountryRepository(
            OfflineCountriesState(
                isPrepared = true,
                offered = emptyList(),
                installed = mapOf("SI" to InstalledCountryRecord(slovenia, installedAtEpochMillis = 1_000L))
            )
        ).apply {
            failNextRefresh = true
        }
        val gatedRepo = GatedRefreshRepository(baseRepo)
        val viewModel = createViewModel(overMap = false, repo = gatedRepo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showCatalogRefreshFailure).isTrue()

            val retryGate = CompletableDeferred<Unit>()
            baseRepo.failNextRefresh = false
            baseRepo.nextCatalogRefreshOverride = seededCountries
            gatedRepo.nextRefreshGate = retryGate

            viewModel.onRefresh()
            viewModel.onRefresh()
            advanceUntilIdle()
            val inFlight = expectMostRecentItem()
            assertThat(inFlight.listPhase).isEqualTo(OfflineListPhase.LOADING)
            assertThat(inFlight.isRetryingCatalogRefresh).isTrue()
            assertThat(inFlight.showCatalogRefreshFailure).isTrue()
            assertThat(baseRepo.refreshCount).isEqualTo(1)

            retryGate.complete(Unit)
            advanceUntilIdle()
            val finished = expectMostRecentItem()
            assertThat(baseRepo.refreshCount).isEqualTo(2)
            assertThat(finished.listPhase).isEqualTo(OfflineListPhase.LOADED)
            assertThat(finished.isRetryingCatalogRefresh).isFalse()
            assertThat(finished.showCatalogRefreshFailure).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun unreadableHoldingsRetriesWithoutNetworkAndRestoresInstalledMapOutlinesWhenFixed() = runTest {
        val slovenia = seededCountries.first { it.id == "SI" }
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(
                isAvailable = false,
                isPrepared = false,
                holdings = OfflineHoldingsState.UNREADABLE
            )
        ).apply {
            failNextRefresh = true
        }
        val coordinator = MapClaimCoordinator()
        val viewModel = createViewModel(overMap = true, repo = repo, coordinator = coordinator)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val unreadable = expectMostRecentItem()
            assertThat(unreadable.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
            assertThat(unreadable.isAvailable).isFalse()
            assertThat(repo.startCount).isEqualTo(1)
            assertThat(repo.refreshCount).isEqualTo(0)
            assertThat(coordinator.activeClaim.value?.countryOutlines).isEmpty()

            // Retrying while still unreadable does not hit the catalog server.
            viewModel.onRefresh()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
            assertThat(repo.startCount).isEqualTo(2)
            assertThat(repo.refreshCount).isEqualTo(0)

            // Restoring local holdings offline restores SI and its installed outline on the map.
            repo.failHoldingsRead = false
            repo.recoveredHoldingsOverride = OfflineCountriesState(
                installed = mapOf("SI" to InstalledCountryRecord(slovenia, installedAtEpochMillis = 1_000L))
            )
            viewModel.onRefresh()
            advanceUntilIdle()
            val recovered = expectMostRecentItem()
            assertThat(recovered.holdings).isEqualTo(OfflineHoldingsState.READY)
            assertThat(recovered.isAvailable).isTrue()
            assertThat(recovered.isPrepared).isTrue()
            assertThat(recovered.downloaded.map { it.country.id }).containsExactly("SI")
            assertThat(recovered.showCatalogRefreshFailure).isTrue()
            val outline = coordinator.activeClaim.value?.countryOutlines?.single()
            assertThat(outline?.countryId).isEqualTo("SI")
            assertThat(outline?.isInstalled).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun tryAgainStaysDisabledThroughCatalogRefreshEvenWhenTheCountryListCannotRebuild() = runTest {
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(isAvailable = false, isPrepared = false, holdings = OfflineHoldingsState.UNREADABLE)
        )
        val listWork = ArrayDeque<Runnable>()
        val dispatcher = Executor { listWork.addLast(it) }.asCoroutineDispatcher()
        val gatedRepo = GatedRefreshRepository(repo)
        val viewModel = createViewModel(overMap = false, repo = gatedRepo, defaultDispatcher = dispatcher)

        viewModel.uiState.test {
            advanceUntilIdle()
            while (listWork.isNotEmpty()) listWork.removeFirst().run()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)

            // Leave the list dispatcher busy. Until this read finishes, another tap would be ignored.
            val read = CompletableDeferred<Unit>()
            repo.startGate = read
            viewModel.onRefresh()
            advanceUntilIdle()
            assertThat(repo.startCount).isEqualTo(2)
            assertThat(viewModel.uiState.value.isRetryingHoldingsRead).isTrue()

            read.complete(Unit)
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.isRetryingHoldingsRead).isFalse()
            assertThat(viewModel.uiState.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)

            val recovery = CompletableDeferred<Unit>()
            val refresh = CompletableDeferred<Unit>()
            repo.startGate = recovery
            gatedRepo.nextRefreshGate = refresh
            repo.failHoldingsRead = false
            viewModel.onRefresh()
            advanceUntilIdle()
            assertThat(repo.startCount).isEqualTo(3)
            assertThat(viewModel.uiState.value.isRetryingHoldingsRead).isTrue()

            recovery.complete(Unit)
            advanceUntilIdle()
            assertThat(repo.state.value.holdings).isEqualTo(OfflineHoldingsState.READY)
            assertThat(viewModel.uiState.value.holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)
            assertThat(viewModel.uiState.value.isRetryingHoldingsRead).isFalse()
            assertThat(viewModel.uiState.value.isRetryingCatalogRefresh).isTrue()
            viewModel.onRefresh()
            advanceUntilIdle()
            assertThat(repo.refreshCount).isEqualTo(0)

            refresh.complete(Unit)
            advanceUntilIdle()
            assertThat(repo.refreshCount).isEqualTo(1)
            assertThat(viewModel.uiState.value.isRetryingCatalogRefresh).isFalse()
            while (listWork.isNotEmpty()) listWork.removeFirst().run()
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.holdings).isEqualTo(OfflineHoldingsState.READY)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun unreadableHoldingsRetryPreventsDuplicateTapsWhileStartInFlightAndLoadsCatalogWhenOnline() = runTest {
        val repo = FakeOfflineCountryRepository(
            OfflineCountriesState(
                isAvailable = false,
                isPrepared = false,
                holdings = OfflineHoldingsState.UNREADABLE
            )
        ).apply {
            nextCatalogRefreshOverride = seededCountries
        }
        val viewModel = createViewModel(overMap = false, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().holdings).isEqualTo(OfflineHoldingsState.UNREADABLE)

            val startGate = CompletableDeferred<Unit>()
            repo.startGate = startGate
            repo.failHoldingsRead = false
            viewModel.onRefresh()
            viewModel.onRefresh()
            advanceUntilIdle()
            val inFlight = expectMostRecentItem()
            assertThat(inFlight.isRetryingHoldingsRead).isTrue()
            assertThat(repo.startCount).isEqualTo(2)

            startGate.complete(Unit)
            advanceUntilIdle()
            val recovered = expectMostRecentItem()
            assertThat(recovered.holdings).isEqualTo(OfflineHoldingsState.READY)
            assertThat(recovered.isRetryingHoldingsRead).isFalse()
            assertThat(recovered.listPhase).isEqualTo(OfflineListPhase.LOADED)
            assertThat(recovered.sections).isNotEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun sloveniaWithElevation() = seededCountries.first { it.id == "SI" }.let { base ->
        base.copy(
            files = base.files + app.openhikes.core.model.OfflineCountryFile(
                role = app.openhikes.core.model.OfflineFileRole.ELEVATION,
                path = "countries/SI-elevation-${base.build}.pmtiles",
                byteCount = 42_000_000L,
                sha256 = "0".repeat(64),
                minimumZoom = 12,
                maximumZoom = 12
            )
        )
    }

    private fun createViewModel(
        overMap: Boolean,
        repo: OfflineCountryRepository,
        tipsRepo: FakeFirstRunTipsRepository = FakeFirstRunTipsRepository(),
        coordinator: MapClaimCoordinator = MapClaimCoordinator(),
        settingsRepo: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        locationFeed: FakeLocationFeed = FakeLocationFeed(),
        defaultDispatcher: CoroutineDispatcher = mainDispatcherRule.testDispatcher
    ): OfflineMapsViewModel = OfflineMapsViewModel(
        overMap = overMap,
        offlineCountryRepository = repo,
        userSettingsRepository = settingsRepo,
        firstRunTipsRepository = tipsRepo,
        mapClaimCoordinator = coordinator,
        locationFeed = locationFeed,
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = defaultDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher)
    )

    private class GatedRefreshRepository(private val delegate: FakeOfflineCountryRepository) :
        OfflineCountryRepository by delegate {
        var nextRefreshGate: CompletableDeferred<Unit>? = null

        override suspend fun refreshCatalog() {
            val gate = nextRefreshGate
            if (gate != null) {
                nextRefreshGate = null
                delegate.setState(delegate.state.value.copy(listPhase = OfflineListPhase.LOADING))
                gate.await()
            }
            delegate.refreshCatalog()
        }
    }
}
