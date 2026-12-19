package app.openhikes.feature.places

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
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
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
            val osmPlace = TrailPoint(
                id = "p-osm",
                hikeId = hikeId,
                coordinate = GeoCoordinate(47.7210, 12.8300),
                name = "Thumsee Spring",
                symbol = TrailPlaceSymbol.WATER.rawValue,
                osm = TrailPlaceOsm("node", 123456L)
            )
            val hike = Hike(
                id = hikeId,
                title = "Thumsee Loop",
                distanceMeters = 1_000.0,
                dateEpochMillis = 10_000L,
                route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290)),
                places = listOf(osmPlace)
            )
            val viewModel = HikePlaceDetailViewModel(
                rawHikeId = hikeId.value,
                photoPinWords = EnglishPhotoPinWords,
                placeId = osmPlace.id,
                hikeRepository = FakeHikeRepository(listOf(hike)),
                userSettingsRepository = FakeUserSettingsRepository(),
                wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
                mapClaimCoordinator = MapClaimCoordinator(),
                trailPlacesOverlayState = TrailPlacesOverlayState(),
                trailPhotosOverlayState = TrailPhotosOverlayState(),
                photoCaptureController = PhotoCaptureController(),
                defaultDispatcher = mainDispatcherRule.testDispatcher
            )

            var nextOpenResult = false
            val shared = mutableListOf<PendingPlaceShare>()
            var hostKey by mutableStateOf(0)

            composeRule.setContent {
                OpenHikesTheme(dynamicColor = false) {
                    key(hostKey) {
                        HikePlaceDetailRoute(
                            hikeId = hikeId,
                            placeId = osmPlace.id,
                            onBack = {},
                            onOpenPlace = {},
                            onCollapseSheet = {},
                            viewModel = viewModel,
                            openShareSheet = { _, share ->
                                shared += share
                                nextOpenResult
                            }
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_SHARE).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(shared).hasSize(1)
            assertThat(shared[0].title).isEqualTo("Thumsee Spring")
            assertThat(shared[0].osmUrl).isEqualTo("https://www.openstreetmap.org/node/123456")
            assertThat(viewModel.uiState.value.pendingShare).isNull()
            assertThat(viewModel.uiState.value.row?.place?.id).isEqualTo(osmPlace.id)
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            hostKey = 1
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(shared).hasSize(1)
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            composeRule.onNodeWithText("Close").performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertDoesNotExist()

            nextOpenResult = true
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_SHARE).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(shared).hasSize(2)
            assertThat(viewModel.uiState.value.pendingShare).isNull()
            assertThat(viewModel.uiState.value.showShareFailure).isFalse()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertDoesNotExist()

            hostKey = 2
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(shared).hasSize(2)
        }

    @Test
    fun placesAroundCardShareFailureAndRetryPreserveSelectedCardWithoutReopeningOnRecreation() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("h-around")
            val hike = Hike(
                id = hikeId,
                title = "Thumsee Loop",
                distanceMeters = 2_000.0,
                dateEpochMillis = 10_000L,
                route = listOf(
                    RouteCoordinate(47.71842, 12.831774),
                    RouteCoordinate(47.719219, 12.830877),
                    RouteCoordinate(47.724008, 12.829098),
                    RouteCoordinate(47.71842, 12.831774)
                )
            )
            val viewModel = PlacesAroundViewModel(
                rawHikeId = hikeId.value,
                hikeRepository = FakeHikeRepository(listOf(hike)),
                userSettingsRepository = FakeUserSettingsRepository(),
                trailPointSource = FakeTrailPointSource(),
                wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
                mapClaimCoordinator = MapClaimCoordinator(),
                mapCameraTracker = MapCameraTracker(),
                trailPlacesOverlayState = TrailPlacesOverlayState(),
                photoCaptureController = PhotoCaptureController(),
                defaultDispatcher = mainDispatcherRule.testDispatcher
            )

            var nextOpenResult = false
            val shared = mutableListOf<PendingPlaceShare>()
            var hostKey by mutableStateOf(0)

            composeRule.setContent {
                OpenHikesTheme(dynamicColor = false) {
                    key(hostKey) {
                        PlacesAroundRoute(
                            hikeId = hikeId,
                            onBack = {},
                            onAddOwnPlace = {},
                            viewModel = viewModel,
                            openShareSheet = { _, share ->
                                shared += share
                                nextOpenResult
                            }
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            val firstPlaceId = viewModel.uiState.value.listing.onTrail.first().id
            viewModel.onSelectPlace(firstPlaceId)
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(shared).hasSize(1)
            assertThat(viewModel.uiState.value.pendingShare).isNull()
            assertThat(viewModel.uiState.value.selectedCard).isNotNull()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            hostKey = 1
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(shared).hasSize(1)

            composeRule.onNodeWithText("Close").performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            nextOpenResult = true
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(shared).hasSize(2)
            assertThat(viewModel.uiState.value.showShareFailure).isFalse()
            assertThat(viewModel.uiState.value.selectedCard).isNotNull()

            hostKey = 2
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(shared).hasSize(2)
        }

    @Test
    fun placesNearbyCardShareFailureAndRetryPreserveSelectedCardWithoutReopeningOnRecreation() =
        runTest(mainDispatcherRule.testDispatcher) {
            val hikeId = HikeId("rec-nearby")
            val here = GeoCoordinate(47.7188, 12.8311)
            val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) }
            val viewModel = PlacesNearbyViewModel(
                rawHikeId = hikeId.value,
                initialLatitude = here.latitude,
                initialLongitude = here.longitude,
                hikeRepository = FakeHikeRepository(
                    listOf(Hike(id = hikeId, title = "Morning Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
                ),
                userSettingsRepository = FakeUserSettingsRepository(),
                recordingController = FakeRecordingController(),
                trailPointSource = FakeTrailPointSource(),
                wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
                mapClaimCoordinator = MapClaimCoordinator(),
                mapCameraTracker = cameraTracker,
                trailPlacesOverlayState = TrailPlacesOverlayState(),
                photoCaptureController = PhotoCaptureController()
            )

            var nextOpenResult = false
            val shared = mutableListOf<PendingPlaceShare>()
            var hostKey by mutableStateOf(0)

            composeRule.setContent {
                OpenHikesTheme(dynamicColor = false) {
                    key(hostKey) {
                        PlacesNearbyRoute(
                            hikeId = hikeId,
                            initialLatitude = here.latitude,
                            initialLongitude = here.longitude,
                            onBack = {},
                            onAddOwnPlace = {},
                            viewModel = viewModel,
                            openShareSheet = { _, share ->
                                shared += share
                                nextOpenResult
                            }
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            val firstPlaceId = viewModel.uiState.value.entries.first().id
            viewModel.onSelectPlace(firstPlaceId)
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(shared).hasSize(1)
            assertThat(viewModel.uiState.value.pendingShare).isNull()
            assertThat(viewModel.uiState.value.selectedCard).isNotNull()
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG).assertIsDisplayed()

            composeRule.onNodeWithText("Close").performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            nextOpenResult = true
            composeRule.onNodeWithTag(OpenHikesTestTags.PLACES_AROUND_CARD_SHARE).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertThat(shared).hasSize(2)
            assertThat(viewModel.uiState.value.showShareFailure).isFalse()
            assertThat(viewModel.uiState.value.selectedCard).isNotNull()

            hostKey = 1
            composeRule.waitForIdle()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertThat(shared).hasSize(2)
        }
}
