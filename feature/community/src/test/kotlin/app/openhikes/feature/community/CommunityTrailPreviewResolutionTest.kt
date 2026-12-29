package app.openhikes.feature.community

import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.MainDispatcherRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityTrailPreviewResolutionTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun directPreviewThatCouldNotAskSaysWhyAndLoadsOnRetry() = runTest {
        val harness = mainDispatcherRule.previewHarness(
            curatedTrailSource = FakeCuratedTrailSource(trailOutage = CuratedTrailOutage.RATE_LIMITED)
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()

        val failed = harness.viewModel.uiState.value
        assertThat(failed.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(failed.failureOutage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)

        harness.curatedSource.trailOutage = CuratedTrailOutage.OFFLINE
        harness.viewModel.onRetry()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.failureOutage).isEqualTo(CuratedTrailOutage.OFFLINE)

        harness.curatedSource.trailOutage = null
        harness.viewModel.onRetry()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(harness.viewModel.uiState.value.failureOutage).isNull()

        harness.curatedSource.byRelationId = mapOf(harness.trail.relationId to harness.trail)
        harness.viewModel.onRetry()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(harness.viewModel.uiState.value.failureOutage).isNull()
        collector.cancel()
    }

    @Test
    fun titleSearchPreviewPublishesItsOwnWeatherWithoutAnAreaPin() = runTest {
        val overlayState = CommunityOverlayState()
        val harness = mainDispatcherRule.previewHarness(
            communityOverlayState = overlayState,
            beforePreview = { session, trail ->
                session.searchTitlesNow(trail.title)
                runCurrent()
                assertThat(session.matchingListings.value.single().id).isEqualTo(trail.listingId)
            }
        )
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val overlay = requireNotNull(overlayState.overlay.value)
        val route = overlay.routes.single()
        assertThat(route.isPreviewed).isTrue()
        assertThat(overlay.pins).isEmpty()
        val midpoint = route.coordinates[route.coordinates.size / 2]
        assertThat(overlay.previewWeather).isEqualTo(WeatherSubject.Place(midpoint, harness.trail.title))

        harness.sessionStore.clearPreviewIfActive(harness.trail.listingId)
        assertThat(overlayState.overlay.value).isNull()
    }

    @Test
    fun listedOnlyRowPinsApproximateLocationRefusesImportWhileUnloadedAndUpgradesOnRetry() = runTest {
        val fullTrail = CommunityTestFixtures.almbachklammTrail()
        val listedOnly = fullTrail.copy(route = emptyList(), distanceMeters = 0.0, trailhead = null)
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(
                trails = listOf(listedOnly),
                isComplete = false,
                outage = CuratedTrailOutage.RATE_LIMITED
            ),
            trailOutage = CuratedTrailOutage.RATE_LIMITED
        )
        val overlayState = CommunityOverlayState()
        val harness = mainDispatcherRule.previewHarness(
            curatedTrailSource = curatedSource,
            communityOverlayState = overlayState,
            beforePreview = { session, _ ->
                session.startBrowsing()
                advanceUntilIdle()
            }
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(overlayState.overlay.value?.pins?.single()?.coordinate).isEqualTo(listedOnly.bounds.center)
        assertThat(harness.sessionStore.snapshot.value.notice)
            .isEqualTo(CuratedTrailNotice.fromOutage(CuratedTrailOutage.RATE_LIMITED, partial = true))
        val failed = harness.viewModel.uiState.value
        assertThat(failed.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(failed.failureOutage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(failed.listing?.title).isEqualTo(fullTrail.title)
        assertThat(failed.listing?.isListedOnly).isTrue()

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.hikeRepo.hikes.first()).isEmpty()

        curatedSource.trailOutage = null
        curatedSource.byRelationId = mapOf(fullTrail.relationId to fullTrail)
        harness.viewModel.onRetry()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val loaded = harness.viewModel.uiState.value
        assertThat(loaded.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(loaded.route.size).isAtLeast(2)
        assertThat(overlayState.overlay.value?.previewWeather)
            .isEqualTo(WeatherSubject.Place(loaded.route[loaded.route.size / 2].coordinate, fullTrail.title))
        assertThat(harness.sessionStore.listingById(fullTrail.listingId)?.hasRoute).isTrue()

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.hikeRepo.hikes.first()).hasSize(1)
        collector.cancel()
    }

    @Test
    fun confirmedAbsentLineOnRetryDropsListedOnlyRowAndPinButRefusalKeepsThem() = runTest {
        val listedOnly = CommunityTestFixtures.almbachklammTrail()
            .copy(route = emptyList(), distanceMeters = 0.0, trailhead = null)
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(
                trails = listOf(listedOnly),
                isComplete = false,
                outage = CuratedTrailOutage.RATE_LIMITED
            ),
            trailOutage = CuratedTrailOutage.RATE_LIMITED
        )
        val overlayState = CommunityOverlayState()
        val harness = mainDispatcherRule.previewHarness(
            curatedTrailSource = curatedSource,
            communityOverlayState = overlayState,
            beforePreview = { session, _ ->
                session.startBrowsing()
                advanceUntilIdle()
            }
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()
        assertThat(harness.sessionStore.listingById(listedOnly.listingId)).isNotNull()
        assertThat(overlayState.overlay.value?.pins).hasSize(1)

        curatedSource.trailOutage = null
        harness.viewModel.onRetry()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(harness.sessionStore.listingById(listedOnly.listingId)).isNull()
        assertThat(harness.sessionStore.snapshot.value.listings).isEmpty()
        assertThat(overlayState.overlay.value?.pins.orEmpty()).isEmpty()
        collector.cancel()
    }
}
