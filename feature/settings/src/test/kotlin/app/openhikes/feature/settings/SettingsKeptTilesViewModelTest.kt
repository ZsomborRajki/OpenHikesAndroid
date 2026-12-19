package app.openhikes.feature.settings

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileUsage
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeBackgroundTrailTracking
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Settings' *Auto-Save Tiles* switch and the map tiles hikes kept, as the Storage section shows them. */
class SettingsKeptTilesViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun autoSaveTilesIsOffUntilTheHikerTurnsItOnAndTheChoiceIsSaved() = runTest {
        val repository = FakeUserSettingsRepository()
        val viewModel = createViewModel(settings = repository)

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

        viewModel.uiState.test {
            assertThat(awaitState { it.isLoaded }.keptTileBytes).isNull()

            keptTiles.setUsage(KeptTileUsage(totalBytes = 4_096L, isMeasured = true))

            awaitState { it.keptTileBytes == 4_096L }
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        keptTiles: FakeKeptTileStore = FakeKeptTileStore(),
        cache: FakeMapCacheRepository = FakeMapCacheRepository()
    ): SettingsViewModel = SettingsViewModel(
        userSettingsRepository = settings,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        hikeRepository = FakeHikeRepository(),
        libraryBackupRepository = FakeLibraryBackupRepository(),
        mapCacheRepository = cache,
        appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
        healthConnectGateway = FakeHealthConnectGateway(),
        proEntitlementRepository = FakeProEntitlementRepository(),
        motionSensorAccess = FakeMotionSensorAccess(),
        backgroundTrailTracking = FakeBackgroundTrailTracking(),
        keptTileStore = keptTiles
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
