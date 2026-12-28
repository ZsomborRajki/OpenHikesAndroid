package app.openhikes.feature.places

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureRequestKind
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.ui.navigation.PlacesAroundRoute as AroundKey
import app.openhikes.core.ui.navigation.PlacesNearbyRoute as NearbyKey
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
class PlaceCardPhotoTest {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val compose = createComposeRule(effectContext = main.testDispatcher)

    private val id = HikeId("photo-hike")
    private val spring = sharedOsmPlace(id)
    private val hut = spring.copy(id = "hut", name = "Hut", coordinate = GeoCoordinate(47.719, 12.831), osm = null)
    private val hike = thumseeLoop(id, listOf(spring, hut))
    private val hikes = FakeHikeRepository(listOf(hike))
    private val photos = PhotoCaptureController()

    @Test
    fun aroundKeepsTheOriginalPlaceForBothLaunchers() = runTest(main.testDispatcher) {
        val model = placesAroundViewModel(id, main.testDispatcher, hikes, photos)
        compose.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlacesAroundRoute(id, onBack = {}, onAddOwnPlace = {}, viewModel = model)
            }
        }
        checkResults(AroundKey(id), model::onSelectPlace) { model.uiState.value.selectedCard }
    }

    @Test
    fun nearbyKeepsTheOriginalPlaceForBothLaunchers() = runTest(main.testDispatcher) {
        val here = hut.coordinate
        val model = placesNearbyViewModel(id, here, hikes, photos)
        compose.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlacesNearbyRoute(id, here.latitude, here.longitude, onBack = {}, onAddOwnPlace = {}, viewModel = model)
            }
        }
        checkResults(NearbyKey(id, here.latitude, here.longitude), model::onSelectPlace) {
            model.uiState.value.selectedCard
        }
    }

    private fun TestScope.checkResults(route: Any, select: (String) -> Unit, card: () -> SelectedAroundCard?) {
        compose.waitForIdle()
        advanceUntilIdle()
        select(spring.id)
        advanceUntilIdle()
        compose.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_CAMERA).performClick()
        val camera = checkNotNull(photos.pendingRequest.value)
        photos.consumeRequest(camera.token)
        select(hut.id)
        advanceUntilIdle()
        compose.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_LIBRARY).performClick()
        val gallery = checkNotNull(photos.pendingRequest.value)
        photos.consumeRequest(gallery.token)
        select(spring.id)
        advanceUntilIdle()

        assertThat(camera.kind).isEqualTo(PhotoCaptureRequestKind.CAMERA)
        assertThat(gallery.kind).isEqualTo(PhotoCaptureRequestKind.LIBRARY)
        val results = listOf(camera, gallery).map { request ->
            val subject = request.subject
            assertThat(subject.routeKey).isEqualTo(route)
            assertThat(subject.hikeId).isEqualTo(id)
            HikePhoto(
                id = request.kind.name,
                hikeId = subject.hikeId,
                capturedAtEpochMillis = 100L,
                coordinate = subject.anchorProvider(null),
                placeId = subject.placeId
            )
        }
        hikes.restoreHikeForTest(hike.copy(photos = results))
        advanceUntilIdle()
        assertThat(card()?.photos?.single()?.id).isEqualTo("CAMERA")
        assertThat(card()?.photos?.single()?.coordinate).isEqualTo(spring.coordinate)
        select(hut.id)
        advanceUntilIdle()
        assertThat(card()?.photos?.single()?.id).isEqualTo("LIBRARY")
        assertThat(card()?.photos?.single()?.coordinate).isEqualTo(hut.coordinate)
    }
}
