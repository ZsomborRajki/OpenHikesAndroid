package app.openhikes.feature.places

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A place route recreated after it opened the share sheet but before its ViewModel's projection
 * caught up still sees the share as pending; it must not open a second chooser. Compose runs on its
 * own dispatcher here so the test can hold the ViewModels' one at that moment.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlaceShareRecreationTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val composeRule = createComposeRule()

    private val shared = mutableListOf<PendingPlaceShare>()
    private var hostKey by mutableStateOf(0)

    @Test
    fun hikePlaceDetailRecreatedBeforeItsStateCatchesUpOpensNoSecondChooser() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("h-detail-recreate")
            val place = sharedOsmPlace(hikeId)
            val viewModel = hikePlaceDetailViewModel(hikeId, place, mainDispatcherRule.testDispatcher)
            host {
                HikePlaceDetailRoute(
                    hikeId = hikeId,
                    placeId = place.id,
                    onBack = {},
                    onOpenPlace = {},
                    onCollapseSheet = {},
                    viewModel = viewModel,
                    openShareSheet = { _, share -> record(share) }
                )
            }
            shareThenRecreateBeforeCatchUp(OpenHikesTestTags.HIKE_PLACE_SHARE) { viewModel.uiState.value.pendingShare }
        }

    @Test
    fun placesAroundRecreatedBeforeItsStateCatchesUpOpensNoSecondChooser() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("h-around-recreate")
            val viewModel = placesAroundViewModel(hikeId, mainDispatcherRule.testDispatcher)
            host {
                PlacesAroundRoute(
                    hikeId = hikeId,
                    onBack = {},
                    onAddOwnPlace = {},
                    viewModel = viewModel,
                    openShareSheet = { _, share -> record(share) }
                )
            }
            viewModel.onSelectPlace(viewModel.uiState.value.listing.onTrail.first().id)
            settle()
            shareThenRecreateBeforeCatchUp(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE) {
                viewModel.uiState.value.pendingShare
            }
            assertThat(viewModel.uiState.value.selectedCard).isNotNull()
        }

    @Test
    fun placesNearbyRecreatedBeforeItsStateCatchesUpOpensNoSecondChooser() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("rec-nearby-recreate")
            val here = GeoCoordinate(47.7188, 12.8311)
            val viewModel = placesNearbyViewModel(hikeId, here)
            host {
                PlacesNearbyRoute(
                    hikeId = hikeId,
                    initialLatitude = here.latitude,
                    initialLongitude = here.longitude,
                    onBack = {},
                    onAddOwnPlace = {},
                    viewModel = viewModel,
                    openShareSheet = { _, share -> record(share) }
                )
            }
            viewModel.onSelectPlace(viewModel.uiState.value.entries.first().id)
            settle()
            shareThenRecreateBeforeCatchUp(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE) {
                viewModel.uiState.value.pendingShare
            }
            assertThat(viewModel.uiState.value.selectedCard).isNotNull()
        }

    private fun record(share: PendingPlaceShare): Boolean {
        shared += share
        return true
    }

    private fun TestScope.host(route: @Composable () -> Unit) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                key(hostKey) { route() }
            }
        }
        settle()
    }

    private fun TestScope.shareThenRecreateBeforeCatchUp(shareTag: String, projectedShare: () -> PendingPlaceShare?) {
        composeRule.onNodeWithTag(shareTag).performClick()
        advanceUntilIdle()
        composeRule.waitForIdle()
        assertThat(shared).hasSize(1)

        // The ViewModels' dispatcher is held: their projection still shows the share as pending.
        assertThat(projectedShare()).isNotNull()
        hostKey += 1
        composeRule.waitForIdle()
        assertThat(shared).hasSize(1)

        settle()
        assertThat(shared).hasSize(1)
        assertThat(projectedShare()).isNull()
    }

    private fun TestScope.settle() {
        repeat(SETTLE_ROUNDS) {
            composeRule.waitForIdle()
            advanceUntilIdle()
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val SETTLE_ROUNDS = 4
    }
}
