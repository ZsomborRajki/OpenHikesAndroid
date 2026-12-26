package app.openhikes.feature.settings

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileUsage
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeBackgroundTrailTracking
import app.openhikes.core.testing.android.FakeDriveSync
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.SettingsCategory
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Storage measures the library and map files only when opened and keeps those figures current. */
class SettingsStorageViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun autoSaveTilesIsOffUntilTheHikerTurnsItOnAndTheChoiceIsSaved() = runTest {
        val repository = FakeUserSettingsRepository()
        val viewModel = createViewModel(settings = repository)
        viewModel.onResume(SettingsCategory.STORAGE)

        viewModel.uiState.test {
            assertThat(awaitState { it.isLoaded }.settings.autoSaveTilesEnabled).isFalse()

            viewModel.onAutoSaveTilesChange(true)

            assertThat(awaitState { it.settings.autoSaveTilesEnabled }.saveError).isNull()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(repository.userSettings.first().autoSaveTilesEnabled).isTrue()
    }

    @Test
    fun deleteAllSavedTilesEmptiesTheHikesKeptTilesAndTheMapCacheAsOnIphone() = runTest {
        val keptTiles = FakeKeptTileStore(
            KeptTileUsage(
                totalBytes = 64_000L,
                tilesByHike = mapOf(HikeId("ridge") to 12),
                bytesByHike = mapOf(HikeId("ridge") to 64_000L),
                isMeasured = true
            )
        )
        val cache = FakeMapCacheRepository(cachedBytes = 20_480L)
        val viewModel = createViewModel(keptTiles = keptTiles, cache = cache)
        viewModel.onResume(SettingsCategory.STORAGE)

        viewModel.uiState.test {
            awaitState { it.keptTileBytes == 64_000L && it.mapCacheBytes == 20_480L }

            viewModel.onDeleteAllKeptTiles()

            val deleted = awaitState { it.keptTileBytes == 0L && it.mapCacheBytes == 0L }
            assertThat(deleted.canClearMapCache).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(keptTiles.clearCalls).isEqualTo(1)
        assertThat(cache.clearCalls).isEqualTo(1)
    }

    @Test
    fun deletingUncountedTilesRestoresAKnownEmptyMeasurement() = runTest {
        val keptTiles = FakeKeptTileStore(KeptTileUsage(isMeasured = true, hasUnreadClaims = true))
        val viewModel = createViewModel(keptTiles = keptTiles, cache = FakeMapCacheRepository(cachedBytes = 0L))
        viewModel.onResume(SettingsCategory.STORAGE)

        viewModel.uiState.test {
            val partial = awaitState { it.hasUnreadTileClaims && it.mapCacheBytes == 0L }
            assertThat(partial.keptTileBytes).isEqualTo(0L)
            assertThat(partial.canClearMapCache).isFalse()

            viewModel.onDeleteAllKeptTiles()

            awaitState { !it.hasUnreadTileClaims && it.keptTileBytes == 0L }
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(keptTiles.clearCalls).isEqualTo(1)
    }

    @Test
    fun aDeleteAllThatLeftTilesBehindSaysSoAndShowsWhatIsLeft() = runTest {
        val keptTiles = FakeKeptTileStore(
            KeptTileUsage(
                totalBytes = 64_000L,
                tilesByHike = mapOf(HikeId("ridge") to 12),
                bytesByHike = mapOf(HikeId("ridge") to 64_000L),
                isMeasured = true
            )
        ).apply { failsReleases = true }
        val viewModel = createViewModel(keptTiles = keptTiles)
        viewModel.onResume(SettingsCategory.STORAGE)

        viewModel.uiState.test {
            assertThat(awaitState { it.keptTileBytes == 64_000L }.keptTilesDeleteFailed).isFalse()

            viewModel.onDeleteAllKeptTiles()

            val failed = awaitState { it.keptTilesDeleteFailed && it.keptTileBytes != null }
            assertThat(failed.keptTileBytes).isEqualTo(64_000L)

            keptTiles.failsReleases = false
            viewModel.onDeleteAllKeptTiles()

            val deleted = awaitState { !it.keptTilesDeleteFailed && it.keptTileBytes == 0L }
            assertThat(deleted.keptTileBytes).isEqualTo(0L)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun keptTilesReadAsMeasuringUntilTheStoreHasLoaded() = runTest {
        val keptTiles = FakeKeptTileStore(KeptTileUsage())
        val viewModel = createViewModel(keptTiles = keptTiles)
        viewModel.onResume(SettingsCategory.STORAGE)

        viewModel.uiState.test {
            assertThat(awaitState { it.isLoaded }.keptTileBytes).isNull()

            keptTiles.setUsage(KeptTileUsage(totalBytes = 4_096L, isMeasured = true))

            awaitState { it.keptTileBytes == 4_096L }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun onlyThePagesThatNeedTheLibraryOrHealthConnectStartTheirWork() = runTest {
        val cache = FakeMapCacheRepository(cachedBytes = 20_480L)
        val hikes = FakeHikeRepository(
            listOf(Hike(id = HikeId("ridge"), title = "Ridge", distanceMeters = 1_000.0, dateEpochMillis = 0L))
        ).apply { simulatedPhotoStorageBytes = 2_048L }
        val viewModel = createViewModel(hikes = hikes, cache = cache)
        viewModel.uiState.test {
            viewModel.onResume(SettingsCategory.HIKING)
            val hiking = awaitState { it.isLoaded }
            assertThat(hiking.healthConnect.isLoaded).isFalse()
            assertThat(cache.measureCalls).isEqualTo(0)

            viewModel.onResume(SettingsCategory.BACKUP)
            val backup = awaitState { it.libraryToBackUp == LibraryToBackUp.HAS_HIKES }
            assertThat(backup.photoStorageBytes).isNull()
            assertThat(cache.measureCalls).isEqualTo(0)

            viewModel.onResume(SettingsCategory.STORAGE)
            awaitState { it.photoStorageBytes == 2_048L && it.mapCacheBytes == 20_480L }
            viewModel.onResume(SettingsCategory.STORAGE)
            hikes.simulatedPhotoStorageBytes = 0L
            hikes.deleteHike(HikeId("ridge")).getOrThrow()
            awaitState { it.libraryToBackUp == LibraryToBackUp.EMPTY && it.photoStorageBytes == 0L }
            assertThat(cache.measureCalls).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun onlyBackupLooksForRetainedOriginalsOnceAndItReflectsTheirRemoval() = runTest {
        val backup = FakeLibraryBackupRepository()
        val viewModel = createViewModel(backup = backup)
        viewModel.uiState.test {
            viewModel.onResume(SettingsCategory.HIKING)
            awaitState { it.isLoaded }
            assertThat(backup.retainedLibraryRefreshes).isEqualTo(0)

            viewModel.onResume(SettingsCategory.BACKUP)
            backup.retainedLibrary.value = RetainedLibraryState(hasFiles = true)
            awaitState { it.retainedLibrary.hasFiles }
            viewModel.onResume(SettingsCategory.BACKUP)
            viewModel.onDeleteRetainedLibrary()
            awaitState { !it.retainedLibrary.hasFiles }
            assertThat(backup.retainedLibraryRefreshes).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun clearIsOfferedOnlyWhileACacheHoldsEntriesNotWhileItsEmptyDatabaseTakesSpace() = runTest {
        val cache = FakeMapCacheRepository(cachedBytes = 20_480L).apply {
            bytesWithNoEntries = 8_192L
            bytesLeftAfterClear = 8_192L
        }
        val viewModel = createViewModel(cache = cache)
        viewModel.onResume(SettingsCategory.STORAGE)

        viewModel.uiState.test {
            val measured = awaitState { it.mapCacheBytes == 20_480L }
            assertThat(measured.canClearMapCache).isTrue()

            viewModel.onClearMapCache()
            val cleared = awaitState { it.mapCacheBytes == 8_192L }
            assertThat(cleared.canClearMapCache).isFalse()

            viewModel.onClearMapCache()
            assertThat(cache.clearCalls).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        keptTiles: FakeKeptTileStore = FakeKeptTileStore(),
        cache: FakeMapCacheRepository = FakeMapCacheRepository(),
        hikes: FakeHikeRepository = FakeHikeRepository(),
        backup: FakeLibraryBackupRepository = FakeLibraryBackupRepository()
    ): SettingsViewModel = SettingsViewModel(
        userSettingsRepository = settings,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        hikeRepository = hikes,
        libraryBackupRepository = backup,
        driveSync = FakeDriveSync(),
        mapCacheRepository = cache,
        appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
        healthConnectGateway = FakeHealthConnectGateway(),
        motionSensorAccess = FakeMotionSensorAccess(),
        backgroundTrailTracking = FakeBackgroundTrailTracking(),
        keptTileStore = keptTiles,
        trailWalkController = FakeTrailWalkController()
    )

    private suspend fun ReceiveTurbine<SettingsUiState>.awaitState(
        predicate: (SettingsUiState) -> Boolean
    ): SettingsUiState {
        while (true) {
            val state = awaitItem()
            if (predicate(state)) return state
        }
    }
}
