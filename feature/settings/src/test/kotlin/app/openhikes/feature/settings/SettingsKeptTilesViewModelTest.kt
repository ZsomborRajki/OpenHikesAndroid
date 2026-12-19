package app.openhikes.feature.settings

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import app.openhikes.core.data.KeepTileOutcome
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.KeptTileUsage
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.ProEntitlement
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

    @Test
    fun aFullStadiaAllowanceIsSaidUntilDeletingAHikesTilesFreesRoom() = runTest {
        val keptTiles = fullStadiaAllowance()
        val viewModel = createViewModel(keptTiles = keptTiles, keys = STADIA_KEYS, pro = entitled())

        viewModel.uiState.test {
            awaitState { it.fullKeptTileQuotas == setOf(KeptTileQuota.STADIA) }

            keptTiles.releaseHike(FILLER)

            assertThat(awaitState { it.fullKeptTileQuotas.isEmpty() }.keptTileBytes).isEqualTo(0L)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theNoteShowsWhileSomeHikeHasNoRoomForAnyOfWhatItMisses() = runTest {
        val keptTiles = FakeKeptTileStore(quotaLimit = { 8L })
        val smallFiller = HikeId("small-filler")
        keptTiles.keep(smallFiller, stadia(x = 1), ByteArray(3))
        keptTiles.keep(FILLER, stadia(x = 2), ByteArray(5))
        keptTiles.keep(HikeId("ridge"), stadia(x = 3), ByteArray(6))
        keptTiles.keep(HikeId("col"), stadia(x = 4), ByteArray(2))
        val viewModel = createViewModel(keptTiles = keptTiles, keys = STADIA_KEYS, pro = entitled())

        viewModel.uiState.test {
            awaitState { it.fullKeptTileQuotas == setOf(KeptTileQuota.STADIA) }

            // Three bytes free: room for the col's tile, still none for the ridge's.
            keptTiles.releaseHike(smallFiller)
            assertThat(awaitState { it.keptTileBytes == 5L }.fullKeptTileQuotas).containsExactly(KeptTileQuota.STADIA)

            // Room for every hike's missing tiles: nothing is out of room, whatever is still missing.
            keptTiles.releaseHike(FILLER)
            assertThat(awaitState { it.keptTileBytes == 0L }.fullKeptTileQuotas).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFullAllowanceForAMapTheHikerCannotUseNowIsNotSaid() = runTest {
        val pro = FakeProEntitlementRepository()
        val lapsed = createViewModel(keptTiles = fullStadiaAllowance(), keys = STADIA_KEYS, pro = pro)
        val keyless = createViewModel(keptTiles = fullStadiaAllowance(), keys = MapProviderKeys.Empty, pro = entitled())

        lapsed.uiState.test {
            assertThat(awaitState { it.keptTileBytes == TILE_BYTES.toLong() }.fullKeptTileQuotas).isEmpty()

            pro.setEntitlement(ProEntitlement.ENTITLED)

            awaitState { it.fullKeptTileQuotas == setOf(KeptTileQuota.STADIA) }
            cancelAndIgnoreRemainingEvents()
        }
        keyless.uiState.test {
            assertThat(awaitState { it.keptTileBytes == TILE_BYTES.toLong() }.fullKeptTileQuotas).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun deletingAllSavedTilesEndsTheNotice() = runTest {
        val keptTiles = fullStadiaAllowance()
        val viewModel = createViewModel(keptTiles = keptTiles, keys = STADIA_KEYS, pro = entitled())

        viewModel.uiState.test {
            awaitState { it.fullKeptTileQuotas.isNotEmpty() }

            viewModel.onDeleteAllKeptTiles()

            val deleted = awaitState { it.keptTileBytes == 0L }
            assertThat(deleted.fullKeptTileQuotas).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(keptTiles.usage.value.refusedByHike).isEmpty()
    }

    /** One hike filled the allowance; the ridge was refused the tile next to it. */
    private suspend fun fullStadiaAllowance(): FakeKeptTileStore {
        val store = FakeKeptTileStore(quotaLimit = { TILE_BYTES.toLong() })
        store.keep(FILLER, stadia(x = 1), ByteArray(TILE_BYTES))
        assertThat(store.keep(HikeId("ridge"), stadia(x = 2), ByteArray(TILE_BYTES)))
            .isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        return store
    }

    private fun stadia(x: Int) = KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z = 15, x = x, y = 11_496)

    private fun entitled() = FakeProEntitlementRepository().apply { setEntitlement(ProEntitlement.ENTITLED) }

    private fun createViewModel(
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        keptTiles: FakeKeptTileStore = FakeKeptTileStore(),
        cache: FakeMapCacheRepository = FakeMapCacheRepository(),
        keys: MapProviderKeys = MapProviderKeys.Empty,
        pro: FakeProEntitlementRepository = FakeProEntitlementRepository()
    ): SettingsViewModel = SettingsViewModel(
        userSettingsRepository = settings,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        hikeRepository = FakeHikeRepository(),
        libraryBackupRepository = FakeLibraryBackupRepository(),
        mapCacheRepository = cache,
        appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
        healthConnectGateway = FakeHealthConnectGateway(),
        proEntitlementRepository = pro,
        motionSensorAccess = FakeMotionSensorAccess(),
        backgroundTrailTracking = FakeBackgroundTrailTracking(),
        keptTileStore = keptTiles,
        mapProviderKeys = keys
    )

    private suspend fun ReceiveTurbine<SettingsUiState>.awaitState(
        predicate: (SettingsUiState) -> Boolean
    ): SettingsUiState {
        while (true) {
            val state = awaitItem()
            if (predicate(state)) return state
        }
    }

    private companion object {
        const val TILE_BYTES = 4_096
        val FILLER = HikeId("filler")
        val STADIA_KEYS = MapProviderKeys(stadiaApiKey = "demo-key")
    }
}
