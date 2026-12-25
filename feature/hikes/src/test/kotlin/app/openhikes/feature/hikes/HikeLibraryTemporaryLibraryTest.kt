package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** My Hikes with no hike to list: a new hiker's library, one not read yet, and one not opened. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeLibraryTemporaryLibraryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun theStandInIsNotAnEmptyLibrary() = runTest {
        val viewModel = createViewModel(LibraryStorage { LibraryStorageState.TEMPORARY })

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.isLoaded).isTrue()
            assertThat(state.isLibraryUnavailable).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theLibraryIsNeitherEmptyNorUnavailableUntilItWasTried() = runTest {
        val opening = CompletableDeferred<LibraryStorageState>()
        val viewModel = createViewModel(LibraryStorage { opening.await() })

        viewModel.uiState.test {
            advanceUntilIdle()
            val early = expectMostRecentItem()
            assertThat(early.isLoaded).isFalse()
            assertThat(early.isLibraryUnavailable).isFalse()

            opening.complete(LibraryStorageState.DURABLE)
            advanceUntilIdle()
            val empty = expectMostRecentItem()
            assertThat(empty.isLoaded).isTrue()
            assertThat(empty.hikes).isEmpty()
            assertThat(empty.isLibraryUnavailable).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(storage: LibraryStorage) = HikeLibraryViewModel(
        hikeRepository = FakeHikeRepository(),
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        mapFocusGate = MapFocusGate(),
        hikeLinks = FakeHikeLinkRepository(),
        importLandings = GpxImportLandings(),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        savedState = SavedStateHandle(),
        libraryStorage = storage
    )
}
