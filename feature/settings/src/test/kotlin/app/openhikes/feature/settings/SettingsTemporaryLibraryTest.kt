package app.openhikes.feature.settings

import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** What Backup has to work with: no hikes yet, hikes, or saved hikes this launch could not open. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsTemporaryLibraryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun theStandInIsNotALibraryWithNothingToBackUp() = runTest {
        val viewModel = createViewModel(LibraryStorage { LibraryStorageState.TEMPORARY })
        viewModel.onResume(SettingsCategory.BACKUP)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().libraryToBackUp).isEqualTo(LibraryToBackUp.UNAVAILABLE)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theLibraryIsNeitherEmptyNorUnavailableUntilItWasTried() = runTest {
        val opening = CompletableDeferred<LibraryStorageState>()
        val viewModel = createViewModel(LibraryStorage { opening.await() })
        viewModel.onResume(SettingsCategory.BACKUP)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().libraryToBackUp).isEqualTo(LibraryToBackUp.READING)

            opening.complete(LibraryStorageState.DURABLE)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().libraryToBackUp).isEqualTo(LibraryToBackUp.EMPTY)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anOpenLibrarySaysWhetherItHoldsAHike() = runTest {
        val hikes = FakeHikeRepository(
            listOf(Hike(id = HikeId("ridge"), title = "Ridge", distanceMeters = 1_000.0, dateEpochMillis = 0L))
        )
        val viewModel = createViewModel(LibraryStorage.Durable, hikes)
        viewModel.onResume(SettingsCategory.BACKUP)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().libraryToBackUp).isEqualTo(LibraryToBackUp.HAS_HIKES)

            hikes.deleteHike(HikeId("ridge")).getOrThrow()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().libraryToBackUp).isEqualTo(LibraryToBackUp.EMPTY)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(storage: LibraryStorage, hikes: FakeHikeRepository = FakeHikeRepository()) =
        SettingsViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = hikes,
            libraryBackupRepository = FakeLibraryBackupRepository(),
            driveSync = FakeDriveSync(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            keptTileStore = FakeKeptTileStore(),
            motionSensorAccess = FakeMotionSensorAccess(),
            backgroundTrailTracking = FakeBackgroundTrailTracking(),
            trailWalkController = FakeTrailWalkController(),
            libraryStorage = storage
        )
}
