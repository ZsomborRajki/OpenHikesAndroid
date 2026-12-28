package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.data.HikeLinkFailure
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HikeLibraryLinkRemovalTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun pendingLinkRemovalOutlivesTheHikeAndAnOfflineRetry() = runTest {
        val links = FakeHikeLinkRepository()
        val viewModel = HikeLibraryViewModel(
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            mapFocusGate = MapFocusGate(),
            hikeLinks = links,
            importLandings = GpxImportLandings(),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.NONE)
            links.pendingStops.value = true
            assertThat(awaitItem().linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.PENDING)

            links.nextStop = HikeLinkFailure.OFFLINE
            viewModel.onRetryLinkRemoval()
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.PENDING)
            links.nextStop = null
            viewModel.onRetryLinkRemoval()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.NONE)
        }
    }
}
