package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import app.openhikes.core.ui.navigation.HikeDetailRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailForegroundTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val first = Hike(
        id = HikeId("a"),
        title = "Lake",
        distanceMeters = 1500.0,
        dateEpochMillis = 0L,
        route = listOf(RouteCoordinate(47.71, 12.83), RouteCoordinate(47.72, 12.84))
    )
    private val second = first.copy(id = HikeId("b"), title = "Ridge", route = first.route.reversed())
    private val firstKey = HikeDetailRoute(first.id)
    private val secondKey = HikeDetailRoute(second.id)
    private val coordinator = MapClaimCoordinator()
    private val repo = FakeHikeRepository(listOf(first, second))
    private val walk = FakeTrailWalkController()
    private var foreground: Hike? = null
    private var profile: RouteProfile? = null
    private val attachments = mutableListOf<HikeId>()
    private val controller = object : TrailWalkController by walk {
        override fun attachForegroundHike(hike: Hike, profile: RouteProfile) {
            assertThat(profile.coordinates).isEqualTo(hike.route.map { it.coordinate })
            attachments += hike.id
            foreground = hike
            this@HikeDetailForegroundTest.profile = profile
        }

        override fun detachForegroundHike(hikeId: HikeId) {
            if (foreground?.id == hikeId) {
                foreground = null
                profile = null
            }
        }
    }

    @Test
    fun poppingBeforeClearingRestoresTheUnchangedTrailAndKeepsTheCurrentWalk() = runTest {
        coordinator.syncBackStack(listOf(firstKey))
        val lower = open(first)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(first)
        val original = checkNotNull(profile)

        coordinator.syncBackStack(listOf(firstKey, secondKey))
        val upper = open(second)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(second)
        walk.emitStartNotice(second.id, second.title)
        val session = walk.sessionState.value

        coordinator.syncBackStack(listOf(firstKey))
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(first)
        assertThat(profile).isSameInstanceAs(original)
        upper.clear()
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(first)
        coordinator.syncBackStack(emptyList())
        advanceUntilIdle()
        assertThat(foreground).isNull()
        lower.clear()
        assertThat(walk.sessionState.value).isEqualTo(session)
        assertThat(walk.endCalls).isEqualTo(0)
    }

    @Test
    fun clearingBeforeStackSyncRestoresOnlyTheLatestCoveredLineUnderAnOverlay() = runTest {
        coordinator.syncBackStack(listOf(firstKey, "photo", secondKey))
        val upper = open(second)
        val lower = open(first)
        coordinator.registerClaim(MapClaim(routeKey = "photo", depth = 1, selectedHikeId = first.id))
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(second)
        attachments.clear()

        val edited = first.copy(title = "Lake path", route = first.route + RouteCoordinate(47.73, 12.85))
        repo.restoreHikeForTest(edited)
        advanceUntilIdle()
        assertThat(attachments).doesNotContain(first.id)
        assertThat(foreground).isEqualTo(second)

        upper.clear()
        advanceUntilIdle()
        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo("photo")
        assertThat(foreground).isEqualTo(edited)
        assertThat(profile?.coordinates).isEqualTo(edited.route.map { it.coordinate })
        coordinator.syncBackStack(listOf(firstKey))
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(edited)
        lower.clear()
        advanceUntilIdle()
        assertThat(foreground).isNull()
    }

    @Test
    fun aMissingTopHikeClearsThePreviousTrailUntilItsOwnProfileArrives() = runTest {
        repo.deleteHike(second.id).getOrThrow()
        coordinator.syncBackStack(listOf(firstKey))
        val lower = open(first)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(first)

        val upper = open(second)
        coordinator.syncBackStack(listOf(firstKey, secondKey))
        advanceUntilIdle()
        assertThat(foreground).isNull()
        repo.restoreHikeForTest(second)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(second)
        repo.replaceRouteForTest(second.id, first.route)
        advanceUntilIdle()
        assertThat(profile?.coordinates).isEqualTo(first.route.map { it.coordinate })

        repo.deleteHike(second.id).getOrThrow()
        advanceUntilIdle()
        assertThat(foreground).isNull()
        upper.clear()
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(first)
        lower.clear()
    }

    private fun open(hike: Hike) = ViewModelStore().apply { put("detail", createViewModel(hike)) }

    private fun createViewModel(hike: Hike) = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        keptTileStore = FakeKeptTileStore(),
        appReviewPrompt = FakeAppReviewPrompt(),
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = controller,
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = coordinator,
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )
}
