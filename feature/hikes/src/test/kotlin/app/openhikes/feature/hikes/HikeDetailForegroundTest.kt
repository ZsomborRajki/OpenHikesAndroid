package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkRecord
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
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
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
    private val highlight = RouteHighlightState()
    private val repo = FakeHikeRepository(listOf(first, second))
    private val walk = FakeTrailWalkController()
    private var foreground: Hike? = null
    private var foregroundGeneration: Long? = null
    private var profile: RouteProfile? = null
    private val attachments = mutableListOf<HikeId>()
    private var selected: HikeId? = null
    private val controller = object : TrailWalkController by walk {
        override fun selectForegroundHike(hikeId: HikeId) {
            selected = hikeId
            foreground = null
            profile = null
        }

        override fun attachForegroundHike(hike: Hike, profile: RouteProfile, generation: Long?) {
            foregroundGeneration = generation
            assertThat(profile.coordinates).isEqualTo(hike.route.map { it.coordinate })
            selected = hike.id
            attachments += hike.id
            foreground = hike
            this@HikeDetailForegroundTest.profile = profile
        }

        override fun detachForegroundHike(hikeId: HikeId) {
            if (selected == hikeId) selected = null
            if (foreground?.id == hikeId) {
                foreground = null
                profile = null
            }
        }
    }

    @Test
    fun aRestoredStartCannotBorrowTheNewProcessGenerationAfterReplacement() = runTest {
        val library = object : HikeRepository by repo {
            override fun hikeGeneration(hikeId: HikeId) = 0L
        }
        coordinator.syncBackStack(listOf(firstKey))
        val saved = SavedStateHandle()
        val detail = createViewModel(first, library, simulated = false, savedState = saved)
        val store = ViewModelStore().apply { put("detail", detail) }
        detail.uiState.test {
            advanceUntilIdle()
            detail.onWalkAction(detail.uiState.value.walkToggle) { _, _ -> }
            assertThat(detail.locationRequests.request.value).isNotNull()
            cancelAndIgnoreRemainingEvents()
        }
        val copy = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        repo.deleteHike(first.id).getOrThrow()
        repo.restoreHikeForTest(first.copy(customName = "Restored"))
        store.clear()
        val restored = createViewModel(first, library, simulated = false, savedState = copy)
        restored.onWalkAction(HikeWalkAction.PermissionResult(grantedFine = true, grantedCoarse = true)) { _, _ -> }
        advanceUntilIdle()
        assertThat(walk.startByHandCalls).isEqualTo(0)
    }

    @Test
    fun actionsFromThePreviousFrameCannotStartOrChangeTheRestoredHike() = runTest {
        var generation = 1L
        val library = object : HikeRepository by repo {
            override fun hikeGeneration(hikeId: HikeId) = generation
        }
        coordinator.syncBackStack(listOf(firstKey))
        val detail = createViewModel(first, library)
        detail.uiState.test {
            advanceUntilIdle()
            val rendered = expectMostRecentItem()
            assertThat(rendered.hikeGeneration).isEqualTo(1L)
            val start = rendered.walkToggle
            val follow = HikeWalkAction.SetAutoFollow(false, rendered.hikeGeneration)

            generation++
            repo.restoreHikeForTest(first.copy(customName = "Restored"))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().hikeGeneration).isEqualTo(2L)

            detail.onWalkAction(start) { _, _ -> }
            detail.onWalkAction(follow) { _, _ -> }
            advanceUntilIdle()
            assertThat(walk.startByHandCalls).isEqualTo(0)
            assertThat(walk.autoFollowChanges).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aPermissionGrantAndQueuedFollowTapBelongToTheOriginalHike() = runTest {
        var generation = 1L
        val library = object : HikeRepository by repo {
            override fun hikeGeneration(hikeId: HikeId) = generation
        }
        coordinator.syncBackStack(listOf(firstKey))
        val detail = createViewModel(first, library, simulated = false)
        detail.uiState.test {
            advanceUntilIdle()
            detail.onWalkAction(detail.uiState.value.walkToggle) { _, _ -> }
            assertThat(detail.locationRequests.request.value).isNotNull()
            detail.onWalkAction(HikeWalkAction.SetAutoFollow(false, detail.uiState.value.hikeGeneration)) { _, _ -> }
            generation++
            repo.restoreHikeForTest(first.copy(customName = "Restored"))
            advanceUntilIdle()
            val grant = HikeWalkAction.PermissionResult(grantedFine = true, grantedCoarse = true)
            detail.onWalkAction(grant) { _, _ -> }
            advanceUntilIdle()
            assertThat(walk.startByHandCalls).isEqualTo(0)
            assertThat(walk.autoFollowChanges).isEmpty()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()

            detail.onWalkAction(detail.uiState.value.walkToggle) { _, _ -> }
            detail.onWalkAction(grant) { _, _ -> }
            detail.onWalkAction(HikeWalkAction.SetAutoFollow(false, detail.uiState.value.hikeGeneration)) { _, _ -> }
            advanceUntilIdle()
            assertThat(walk.startByHandCalls).isEqualTo(1)
            assertThat(walk.autoFollowChanges).containsExactly(first.id to false)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun backKeepsTheGenerationThatSuppliedTheProfileUntilTheNewRowIsRead() = runTest {
        var generation = 1L
        var subscriptions = 0
        val counted = object : HikeRepository by repo {
            override fun hikeGeneration(hikeId: HikeId) = generation
            override fun observeHike(hikeId: HikeId) = repo.observeHike(hikeId).onStart { subscriptions++ }
        }
        coordinator.syncBackStack(listOf(firstKey))
        val lower = ViewModelStore().apply { put("detail", createViewModel(first, counted)) }
        advanceUntilIdle()
        val original = checkNotNull(profile)
        coordinator.syncBackStack(listOf(firstKey, secondKey))
        val upper = open(second)
        advanceUntilIdle()
        generation++
        coordinator.syncBackStack(listOf(firstKey))
        advanceUntilIdle()
        assertThat(foregroundGeneration).isEqualTo(1L)
        assertThat(subscriptions).isEqualTo(1)
        repo.restoreHikeForTest(first.copy(customName = "Restored"))
        advanceUntilIdle()
        assertThat(foregroundGeneration).isEqualTo(2L)
        assertThat(profile).isSameInstanceAs(original)
        assertThat(subscriptions).isEqualTo(2)
        upper.clear()
        lower.clear()
    }

    @Test
    fun aShortcutSelectsItsTrailBeforeTheFirstProfileAndBackRestoresTheEarlierSelectionImmediately() = runTest {
        coordinator.syncBackStack(listOf(firstKey))
        val lower = open(first)
        advanceUntilIdle()
        preparation.hold = true
        coordinator.syncBackStack(listOf(firstKey, secondKey))
        val upper = open(second)
        assertThat(selected).isEqualTo(second.id)
        advanceUntilIdle()
        assertThat(selected).isEqualTo(second.id)
        assertThat(foreground).isNull()
        coordinator.syncBackStack(listOf(firstKey))
        assertThat(selected).isEqualTo(first.id)
        preparation.release()
        advanceUntilIdle()
        upper.clear()
        assertThat(selected).isEqualTo(first.id)
        assertThat(foreground).isEqualTo(first)
        lower.clear()
        assertThat(selected).isNull()
    }

    @Test
    fun aClosingDetailCannotReplaceOrReleaseTheNextEntryForTheSameHike() = runTest {
        coordinator.syncBackStack(listOf(firstKey))
        val earlier = open(first)
        advanceUntilIdle()
        coordinator.syncBackStack(emptyList())
        coordinator.syncBackStack(listOf(firstKey))
        preparation.hold = true
        val reopened = open(first)
        advanceUntilIdle()
        assertThat(selected).isEqualTo(first.id)
        assertThat(foreground).isNull()
        attachments.clear()
        repo.replaceRouteForTest(first.id, first.route.reversed())
        advanceUntilIdle()
        preparation.release()
        advanceUntilIdle()
        assertThat(attachments).containsExactly(first.id)
        walk.setProgress(
            TrailWalkProgressState(
                followMarkerHikeId = first.id,
                followMarkerRouteRevision = TrailWalkRecord.routeRevision(first.route.reversed()),
                followMarkerDistanceMeters = 55.0
            )
        )
        advanceUntilIdle()
        val pin = checkNotNull(highlight.highlight.value)
        earlier.clear()
        advanceUntilIdle()
        assertThat(highlight.highlight.value).isEqualTo(pin)
        assertThat(selected).isEqualTo(first.id)
        assertThat(foreground?.route).isEqualTo(first.route.reversed())
        reopened.clear()
        assertThat(selected).isNull()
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
    fun backWhileAChangedLineIsBeingMeasuredNeverAttachesTheEarlierLine() = runTest {
        coordinator.syncBackStack(listOf(firstKey))
        val lower = open(first)
        advanceUntilIdle()
        coordinator.syncBackStack(listOf(firstKey, secondKey))
        val upper = open(second)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(second)
        attachments.clear()

        preparation.hold = true
        repo.replaceRouteForTest(first.id, first.route.reversed())
        advanceUntilIdle()
        val latest = first.copy(route = first.route + RouteCoordinate(47.73, 12.85))
        repo.restoreHikeForTest(latest)
        advanceUntilIdle()
        coordinator.syncBackStack(listOf(firstKey))
        advanceUntilIdle()
        assertThat(attachments).isEmpty()
        assertThat(foreground).isNull()
        upper.clear()
        preparation.release()
        advanceUntilIdle()
        assertThat(attachments).containsExactly(first.id)
        assertThat(foreground).isEqualTo(latest)
        lower.clear()
    }

    @Test
    fun backDropsTheEarlierFollowPinWhileTheVerifiedLineIsBeingMeasured() = runTest {
        coordinator.syncBackStack(listOf(firstKey))
        val lower = open(first)
        advanceUntilIdle()
        val marker = TrailWalkProgressState(
            followMarkerHikeId = first.id,
            followMarkerRouteRevision = TrailWalkRecord.routeRevision(first.route),
            followMarkerDistanceMeters = 55.0
        )
        walk.setProgress(marker)
        advanceUntilIdle()
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(checkNotNull(profile).coordinateAt(55.0))
        coordinator.syncBackStack(listOf(firstKey, secondKey))
        val upper = open(second)
        walk.setProgress(TrailWalkProgressState())
        advanceUntilIdle()
        coordinator.syncBackStack(listOf(firstKey))
        upper.clear()
        advanceUntilIdle()
        // The controller has cleared its projection. Back cannot restore that pin, even
        // before any new line or fix arrives.
        assertThat(highlight.highlight.value).isNull()

        val reversed = first.route.reversed()
        preparation.hold = true
        repo.replaceRouteForTest(first.id, reversed)
        walk.setProgress(marker.copy(followMarkerRouteRevision = TrailWalkRecord.routeRevision(reversed)))
        advanceUntilIdle()
        assertThat(highlight.highlight.value).isNull()
        preparation.release()
        advanceUntilIdle()
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(RouteProfile.from(reversed).coordinateAt(55.0))
        lower.clear()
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
    fun deletionReleasesTheSelectionEvenBeforeTheScreenClosesAndBackCannotReselectIt() = runTest {
        coordinator.syncBackStack(listOf(firstKey))
        val lower = open(first)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(first)
        repo.deleteHike(first.id).getOrThrow()
        advanceUntilIdle()
        assertThat(selected).isNull()
        assertThat(foreground).isNull()

        coordinator.syncBackStack(listOf(firstKey, secondKey))
        val upper = open(second)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(second)
        coordinator.syncBackStack(listOf(firstKey))
        assertThat(selected).isNull()
        assertThat(foreground).isNull()

        repo.restoreHikeForTest(first)
        advanceUntilIdle()
        assertThat(foreground).isEqualTo(first)
        upper.clear()
        lower.clear()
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

    @Test
    fun detailAndForegroundShareOneObservationAndOneProfilePerLine() = runTest {
        var subscriptions = 0
        var completions = 0
        val counted = object : HikeRepository by repo {
            override fun observeHike(hikeId: HikeId) = repo.observeHike(hikeId)
                .onStart { subscriptions++ }
                .onCompletion { completions++ }
        }
        coordinator.syncBackStack(listOf(firstKey))
        val detail = createViewModel(first, counted)
        val store = ViewModelStore().apply { put("detail", detail) }
        detail.uiState.test {
            advanceUntilIdle()
            val original = checkNotNull(expectMostRecentItem().profile)
            assertThat(subscriptions).isEqualTo(1)
            assertThat(profile).isSameInstanceAs(original)

            val photo = HikePhoto(id = "summit", hikeId = first.id, capturedAtEpochMillis = 100L)
            repo.restoreHikeForTest(first.copy(photos = listOf(photo)))
            advanceUntilIdle()
            val updated = expectMostRecentItem()
            assertThat(updated.orderedPhotos).containsExactly(photo)
            assertThat(updated.profile).isSameInstanceAs(original)
            assertThat(profile).isSameInstanceAs(original)

            val elevated = first.route.mapIndexed { i, point -> point.copy(elevationMeters = 500.0 + i) }
            repo.replaceRouteForTest(first.id, elevated)
            advanceUntilIdle()
            val filled = expectMostRecentItem()
            assertThat(filled.profile?.samples).hasSize(2)
            assertThat(filled.profile).isNotSameInstanceAs(original)
            assertThat(profile).isSameInstanceAs(filled.profile)

            repo.deleteHike(first.id).getOrThrow()
            advanceUntilIdle()
            val deleted = expectMostRecentItem()
            assertThat(deleted.hike).isNull()
            assertThat(deleted.profile).isNull()
            assertThat(foreground).isNull()
            assertThat(subscriptions).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
        store.clear()
        advanceUntilIdle()
        assertThat(completions).isEqualTo(1)
    }

    private val preparation = object : CoroutineDispatcher() {
        var hold = false
        private val waiting = mutableListOf<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (hold) waiting += context to block else mainDispatcherRule.testDispatcher.dispatch(context, block)
        }

        fun release() {
            hold = false
            waiting.forEach { (context, block) -> dispatch(context, block) }
            waiting.clear()
        }
    }

    private fun open(hike: Hike) = ViewModelStore().apply { put("detail", createViewModel(hike)) }

    private fun createViewModel(
        hike: Hike,
        repository: HikeRepository = repo,
        simulated: Boolean = true,
        savedState: SavedStateHandle = SavedStateHandle()
    ): HikeDetailViewModel = HikeDetailViewModel(
        savedState = savedState,
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        keptTileStore = FakeKeptTileStore(),
        appReviewPrompt = FakeAppReviewPrompt(),
        hikeRepository = repository,
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = controller,
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = coordinator,
        routeHighlightState = highlight,
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = simulated)),
        defaultDispatcher = preparation,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )
}
