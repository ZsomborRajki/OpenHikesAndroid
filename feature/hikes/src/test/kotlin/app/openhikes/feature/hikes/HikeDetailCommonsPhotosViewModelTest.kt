package app.openhikes.feature.hikes

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Asking Wikimedia Commons for photos along a hike that has none, from its Hike Detail screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailCommonsPhotosViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun asksCommonsAboutAnOwedHikeOnceAndWithdrawsWhenTheScreenLeaves() = runTest {
        val hike = sampleDetailHike()
        val search = FakeHikeCommonsPhotoSearch()
        val viewModel = createViewModel(hike = hike, commonsPhotoSearch = search)
        val store = ViewModelStore().apply { put("detail", viewModel) }

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isSearchingCommonsPhotos).isTrue()
            assertThat(search.questions.single().route).isEqualTo(hike.route)
            assertThat(search.questions.single().hikeId).isEqualTo(hike.id)
            cancelAndIgnoreRemainingEvents()
        }

        store.clear()
        advanceUntilIdle()
        assertThat(search.questions.single().isWithdrawn).isTrue()
    }

    @Test
    fun turningTheSwitchOffWithdrawsTheQuestionAndAHikeWithPhotosIsNeverAsked() = runTest {
        val hike = sampleDetailHike()
        val settings = FakeUserSettingsRepository()
        val search = FakeHikeCommonsPhotoSearch()
        val viewModel = createViewModel(hike = hike, userSettingsRepository = settings, commonsPhotoSearch = search)

        viewModel.uiState.test {
            advanceUntilIdle()
            val question = search.questions.single()
            settings.setCommonsPhotosEnabled(false)
            advanceUntilIdle()
            assertThat(question.isWithdrawn).isTrue()
            assertThat(question.keeps()).isFalse()
            assertThat(expectMostRecentItem().isSearchingCommonsPhotos).isFalse()
            cancelAndIgnoreRemainingEvents()
        }

        val photographed = hike.copy(
            id = HikeId("photographed"),
            photos = listOf(HikePhoto(id = "own", hikeId = HikeId("photographed"), capturedAtEpochMillis = 0L))
        )
        val quiet = FakeHikeCommonsPhotoSearch()
        val other = createViewModel(hike = photographed, commonsPhotoSearch = quiet)
        other.uiState.test {
            advanceUntilIdle()
            assertThat(quiet.questions).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
<<<<<<< HEAD
    fun answeredZeroPhotoHikeAndSwitchOffPreventCommonsQuestions() = runTest {
        val answeredEmpty = sampleDetailHike().copy(id = HikeId("answered-empty"), commonsPhotosAsked = true)
        val answeredSearch = FakeHikeCommonsPhotoSearch()
        val answeredViewModel = createViewModel(hike = answeredEmpty, commonsPhotoSearch = answeredSearch)
        answeredViewModel.uiState.test {
            advanceUntilIdle()
            assertThat(answeredSearch.questions).isEmpty()
            assertThat(expectMostRecentItem().isSearchingCommonsPhotos).isFalse()
            cancelAndIgnoreRemainingEvents()
        }

        val disabledSettings = FakeUserSettingsRepository().apply { setCommonsPhotosEnabled(false) }
        val disabledSearch = FakeHikeCommonsPhotoSearch()
        val disabledViewModel = createViewModel(
            hike = sampleDetailHike().copy(id = HikeId("unanswered-off"), commonsPhotosAsked = false),
            userSettingsRepository = disabledSettings,
            commonsPhotoSearch = disabledSearch
        )
        disabledViewModel.uiState.test {
            advanceUntilIdle()
            assertThat(disabledSearch.questions).isEmpty()
            assertThat(expectMostRecentItem().isSearchingCommonsPhotos).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun staysSilentWhileCommonsPhotosDisabledUntilHikerOptsIn() = runTest {
        val hike = sampleDetailHike()
        val settings = FakeUserSettingsRepository(UserSettings(commonsPhotosEnabled = false))
        val search = FakeHikeCommonsPhotoSearch()
        val viewModel = createViewModel(hike = hike, userSettingsRepository = settings, commonsPhotoSearch = search)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(search.questions).isEmpty()
            assertThat(expectMostRecentItem().isSearchingCommonsPhotos).isFalse()

            settings.setCommonsPhotosEnabled(true)
            advanceUntilIdle()
            assertThat(search.questions.single().hikeId).isEqualTo(hike.id)
            assertThat(search.questions.single().route).isEqualTo(hike.route)
            assertThat(expectMostRecentItem().isSearchingCommonsPhotos).isTrue()
>>>>>>> a4b58e54
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(
        hike: Hike,
        userSettingsRepository: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        commonsPhotoSearch: FakeHikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch()
    ): HikeDetailViewModel = HikeDetailViewModel(
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = FakeHikeRepository(listOf(hike)),
        userSettingsRepository = userSettingsRepository,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = FakeTrailWalkController(),
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = commonsPhotoSearch,
        mapProviderKeys = MapProviderKeys.Empty,
        proEntitlementRepository = FakeProEntitlementRepository(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        watchTrailSender = FakeWatchTrailSender()
    )

    private fun sampleDetailHike(): Hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
        )
    )
}
