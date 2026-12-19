package app.openhikes.feature.places

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlaceShareTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val composeRule = createComposeRule(effectContext = mainDispatcherRule.testDispatcher)

    private val shared = mutableListOf<PendingPlaceShare>()
    private var nextOpenResult = false
    private var hostKey by mutableStateOf(0)

    @Test
    fun sharePlaceBuildsExpectedSubjectCoordinatesAndUrlsAndHandlesChooserFailures() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launched = mutableListOf<Intent>()
        val osmPlace = PendingPlaceShare(
            title = "Thumsee Spring",
            coordinate = GeoCoordinate(47.721, 12.83),
            osmUrl = "https://www.openstreetmap.org/node/123456"
        )

        val openedOsm = sharePlace(context, osmPlace, startActivity = { launched += it })
        assertThat(openedOsm).isTrue()
        val osmChooser = launched.single()
        assertThat(osmChooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        val osmSend = checkNotNull(osmChooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(osmSend.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(osmSend.type).isEqualTo("text/plain")
        assertThat(osmSend.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("Thumsee Spring")
        assertThat(osmSend.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo(
            "Thumsee Spring\n47.72100° N, 12.83000° E\nhttps://www.openstreetmap.org/node/123456"
        )

        launched.clear()
        val ownPlace = PendingPlaceShare(
            title = "Boathouse",
            coordinate = GeoCoordinate(47.7185, 12.8318),
            osmUrl = null
        )
        val openedOwn = sharePlace(context, ownPlace, startActivity = { launched += it })
        assertThat(openedOwn).isTrue()
        val ownSend = checkNotNull(launched.single().getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(ownSend.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("Boathouse")
        assertThat(ownSend.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo(
            "Boathouse\n47.71850° N, 12.83180° E\ngeo:47.718500,12.831800?q=47.718500,12.831800(Boathouse)"
        )

        assertThat(
            sharePlace(context, osmPlace, startActivity = { throw ActivityNotFoundException("no chooser") })
        ).isFalse()
        assertThat(
            sharePlace(context, osmPlace, startActivity = { throw SecurityException("denied") })
        ).isFalse()
    }

    @Test
    fun hikePlaceDetailShareFailureAllowsRetryWithoutLosingPlaceAndRecreationDoesNotReopenChooser() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("h-detail")
            val osmPlace = sharedOsmPlace(hikeId)
            val viewModel = hikePlaceDetailViewModel(hikeId, osmPlace, mainDispatcherRule.testDispatcher)
            host {
                HikePlaceDetailRoute(
                    hikeId = hikeId,
                    placeId = osmPlace.id,
                    onBack = {},
                    onOpenPlace = {},
                    onCollapseSheet = {},
                    viewModel = viewModel,
                    openShareSheet = { _, share -> record(share) }
                )
            }

            tapShare(OpenHikesTestTags.HIKE_PLACE_SHARE)
            assertThat(shared).hasSize(1)
            assertThat(shared[0].title).isEqualTo("Thumsee Spring")
            assertThat(shared[0].osmUrl).isEqualTo("https://www.openstreetmap.org/node/123456")
            assertThat(viewModel.uiState.value.pendingShare).isNull()
            assertThat(viewModel.uiState.value.row?.place?.id).isEqualTo(osmPlace.id)
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            recreate()
            assertThat(shared).hasSize(1)
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            dismissError()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertDoesNotExist()

            nextOpenResult = true
            tapShare(OpenHikesTestTags.HIKE_PLACE_SHARE)
            assertThat(shared).hasSize(2)
            assertThat(viewModel.uiState.value.pendingShare).isNull()
            assertThat(viewModel.uiState.value.showShareFailure).isFalse()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertDoesNotExist()

            recreate()
            assertThat(shared).hasSize(2)
        }

    @Test
    fun placesAroundCardShareFailureAndRetryPreserveSelectedCardWithoutReopeningOnRecreation() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("h-around")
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

            failThenRetryCardShare(
                pendingShare = { viewModel.uiState.value.pendingShare },
                showShareFailure = { viewModel.uiState.value.showShareFailure },
                hasSelectedCard = { viewModel.uiState.value.selectedCard != null }
            )
        }

    @Test
    fun placesNearbyCardShareFailureAndRetryPreserveSelectedCardWithoutReopeningOnRecreation() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("rec-nearby")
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

            failThenRetryCardShare(
                pendingShare = { viewModel.uiState.value.pendingShare },
                showShareFailure = { viewModel.uiState.value.showShareFailure },
                hasSelectedCard = { viewModel.uiState.value.selectedCard != null }
            )
        }

    /** A card's share that could not start keeps the card for a retry, and no recreation reopens it. */
    private fun TestScope.failThenRetryCardShare(
        pendingShare: () -> PendingPlaceShare?,
        showShareFailure: () -> Boolean,
        hasSelectedCard: () -> Boolean
    ) {
        tapShare(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE)
        assertThat(shared).hasSize(1)
        assertThat(pendingShare()).isNull()
        assertThat(hasSelectedCard()).isTrue()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

        recreate()
        assertThat(shared).hasSize(1)
        dismissError()

        nextOpenResult = true
        tapShare(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE)
        assertThat(shared).hasSize(2)
        assertThat(showShareFailure()).isFalse()
        assertThat(hasSelectedCard()).isTrue()

        recreate()
        assertThat(shared).hasSize(2)
    }

    private fun record(share: PendingPlaceShare): Boolean {
        shared += share
        return nextOpenResult
    }

    private fun TestScope.host(route: @Composable () -> Unit) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                key(hostKey) { route() }
            }
        }
        settle()
    }

    private fun TestScope.tapShare(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        settle()
    }

    private fun TestScope.recreate() {
        hostKey += 1
        settle()
    }

    private fun TestScope.dismissError() {
        composeRule.onNodeWithText("Close").performClick()
        settle()
    }

    private fun TestScope.settle() {
        repeat(SETTLE_ROUNDS) {
            composeRule.waitForIdle()
            advanceUntilIdle()
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val SETTLE_ROUNDS = 2
    }
}
