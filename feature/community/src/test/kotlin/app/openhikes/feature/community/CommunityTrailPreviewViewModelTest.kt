package app.openhikes.feature.community

import android.content.Context
import android.database.SQLException
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeLandings
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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
class CommunityTrailPreviewViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun loadsTrailEnrichesElevationPublishesCommonsPinsScrubsAndImports() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val loaded = harness.viewModel.uiState.value
        assertThat(loaded.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(loaded.hasElevationChart).isTrue()
        assertThat(loaded.hasFilledElevation).isTrue()
        assertThat(loaded.photos).hasSize(2)
        assertThat(harness.sessionStore.photosForOwner(harness.trail.listingId)).hasSize(2)
        assertThat(
            harness.photosOverlayState.claimFor(CommunityTrailPreviewRoute(harness.trail.listingId))?.overlay?.pins
        ).hasSize(2)

        harness.viewModel.onScrubDistance(500.0)
        assertThat(harness.viewModel.scrubDistanceMeters.value).isWithin(0.1).of(500.0)
        assertThat(harness.highlightState.highlight.value).isNotNull()

        harness.viewModel.onImport()
        advanceUntilIdle()

        val importedId = harness.viewModel.uiState.value.pendingOpenHikeId
        assertThat(importedId).isNotNull()
        assertThat(harness.hikeRepo.hikes.first().single().importedFromListingId).isEqualTo(harness.trail.listingId)
        assertThat(harness.viewModel.uiState.value.isSaved).isTrue()
        collector.cancel()
    }

    @Test
    fun showsACompletedThumbnailAndPinWhileTheEarlierOneIsStillDownloading() = runTest {
        val releaseEarlierPhoto = CompletableDeferred<Unit>()
        val harness = createHarness(configureCommons = {
            trailPhotos = trailPhotos.reversed()
            reportsLandings = true
            afterLanding = { photo -> if (photo.pageId == 9002) releaseEarlierPhoto.await() }
        })
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val route = CommunityTrailPreviewRoute(harness.trail.listingId)

        advanceUntilIdle()

        val partial = harness.viewModel.uiState.value
        assertThat(partial.isSearchingPhotos).isTrue()
        assertThat(partial.pickedPhotoIds).containsExactly("commons:9001", "commons:9002").inOrder()
        assertThat(partial.photos.map { it.pageId }).containsExactly(9002)
        assertThat(harness.sessionStore.photosForOwner(harness.trail.listingId).map { it.pageId }).containsExactly(9002)
        val pins = harness.photosOverlayState.claimFor(route)?.overlay?.pins.orEmpty()
        assertThat(pins.map { it.pin.photo.id }).containsExactly(partial.photos.single().id)

        releaseEarlierPhoto.complete(Unit)
        advanceUntilIdle()

        val finished = harness.viewModel.uiState.value
        assertThat(finished.photos.map { it.pageId }).containsExactly(9001, 9002).inOrder()
        assertThat(finished.pickedPhotoIds).isEmpty()
        assertThat(finished.isSearchingPhotos).isFalse()
        assertThat(harness.photosOverlayState.claimFor(route)?.overlay?.pins).hasSize(2)
        collector.cancel()
    }

    @Test
    fun aPhotoWhoseDownloadFailedKeepsNoPlaceOnceTheSearchIsOver() = runTest {
        val releaseSearch = CompletableDeferred<Unit>()
        val harness = createHarness(configureCommons = {
            undeliveredPhotos = listOf(trailPhotos.first())
            trailPhotos = listOf(trailPhotos.last())
            reportsLandings = true
            afterLanding = { releaseSearch.await() }
        })
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.pickedPhotoIds).hasSize(2)

        releaseSearch.complete(Unit)
        advanceUntilIdle()

        val finished = harness.viewModel.uiState.value
        assertThat(finished.photos.map { it.pageId }).containsExactly(9002)
        assertThat(finished.pickedPhotoIds).isEmpty()
        assertThat(finished.isSearchingPhotos).isFalse()
        collector.cancel()
    }

    @Test
    fun keepsTheCalloutOpenWhenAnotherPhotoJoinsItsPinUntilThatPinIsTapped() = runTest {
        val releaseEarlierPhoto = CompletableDeferred<Unit>()
        val harness = createHarness(configureCommons = {
            val first = trailPhotos.first()
            val second = trailPhotos.last().copy(
                coordinate = first.coordinate,
                distanceAlongRouteMeters = first.distanceAlongRouteMeters
            )
            trailPhotos = listOf(second, first)
            reportsLandings = true
            afterLanding = { photo -> if (photo.id == second.id) releaseEarlierPhoto.await() }
        })
        val route = CommunityTrailPreviewRoute(harness.trail.listingId)

        advanceUntilIdle()

        val claim = requireNotNull(harness.photosOverlayState.claimFor(route))
        val landed = claim.overlay.pins.single().id
        claim.handler?.onTapPhotoPin(landed)
        val selected = requireNotNull(harness.photosOverlayState.claimFor(route)).overlay
        assertThat(selected.selectedPin?.id).isEqualTo(landed)

        releaseEarlierPhoto.complete(Unit)
        advanceUntilIdle()

        val finished = requireNotNull(harness.photosOverlayState.claimFor(route)).overlay
        val group = finished.pins.single()
        assertThat(group.pin.photoIds).containsExactly(group.id, landed).inOrder()
        assertThat(finished.selectedPin).isEqualTo(group)
        assertThat(finished.selectionToken).isEqualTo(selected.selectionToken)

        claim.handler?.onTapPhotoPin(group.id)
        assertThat(harness.photosOverlayState.claimFor(route)?.overlay?.selectedPin).isNull()
    }

    @Test
    fun partialSaveStaysOnThePreviewAndRetryOffersThisVisitsDownloads() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()
        harness.hikeRepo.nextCommunityPhotoFailureIndices = setOf(1)

        harness.viewModel.onImport()
        advanceUntilIdle()

        val partial = harness.viewModel.uiState.value
        assertThat(partial.isSaved).isTrue()
        assertThat(partial.pendingOpenHikeId).isNull()
        assertThat(partial.missingPhotoCount).isEqualTo(1)
        assertThat(partial.photoRetryFailed).isFalse()

        harness.hikeRepo.nextCommunityPhotoRetryFailure = SQLException("database or disk is full")
        harness.viewModel.onRetryFailedPhotos()
        advanceUntilIdle()

        val refused = harness.viewModel.uiState.value
        assertThat(refused.missingPhotoCount).isEqualTo(1)
        assertThat(refused.isRetryingPhotos).isFalse()
        assertThat(refused.photoRetryFailed).isTrue()

        harness.viewModel.onRetryFailedPhotos()
        advanceUntilIdle()

        val retried = harness.viewModel.uiState.value
        assertThat(retried.photoRetryFailed).isFalse()
        assertThat(retried.missingPhotoCount).isEqualTo(0)
        assertThat(retried.isRetryingPhotos).isFalse()
        assertThat(harness.hikeRepo.communityPhotoRetryStagedIds.last())
            .containsExactlyElementsIn(partial.photos.map { it.id })
        assertThat(harness.hikeRepo.observeHike(partial.existingHikeId!!).first()!!.photos).hasSize(2)
        collector.cancel()
    }

    @Test
    fun aSaveFinishesAfterTheHikerLeavesWithThePhotosThatHadArrivedAndIsOwedTheRest() = runTest {
        val harness = createHarness(configureCommons = {
            reportsLandings = true
            afterLanding = { awaitCancellation() }
        })
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.photos).hasSize(1)
        assertThat(harness.viewModel.uiState.value.pickedPhotoIds).hasSize(2)

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.isImporting).isTrue()
        assertThat(harness.hikeRepo.hikes.first()).isEmpty()

        harness.leavePreview()
        advanceUntilIdle()

        val saved = harness.hikeRepo.hikes.first().single()
        assertThat(saved.importedFromListingId).isEqualTo(harness.trail.listingId)
        assertThat(harness.hikeRepo.observeHike(saved.id).first()!!.photos).hasSize(1)
        assertThat(harness.hikeRepo.observeMissingCommunityPhotoCount(saved.id).first()).isEqualTo(1)
        // The hiker is told where they are now; nothing opens over it by itself.
        assertThat(harness.landings.landed.map { it.id }).containsExactly(saved.id)
        collector.cancel()
    }

    @Test
    fun aSaveThatFailsAfterTheHikerLeftIsNotSilent() = runTest {
        val harness = createHarness()
        advanceUntilIdle()
        harness.hikeRepo.communityImportGate = CompletableDeferred()
        harness.hikeRepo.nextCommunityImportFailure = IOException("disk full")
        harness.viewModel.onImport()
        advanceUntilIdle()

        harness.leavePreview()
        advanceUntilIdle()
        assertThat(harness.trailSaver.failures.value).isEmpty()
        harness.hikeRepo.communityImportGate?.complete(Unit)
        advanceUntilIdle()

        val failure = harness.trailSaver.failures.value.single()
        assertThat(failure.title).isEqualTo(harness.trail.title)
        assertThat(harness.landings.landed).isEmpty()
        harness.trailSaver.onFailureDismissed(failure.token)
        assertThat(harness.trailSaver.failures.value).isEmpty()
    }

    @Test
    fun aSaveThatFailsOnThePreviewIsSaidThereOnlyAndNotAgainAfterLeaving() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.hikeRepo.nextCommunityImportFailure = IOException("disk full")

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.importError).isTrue()
        assertThat(harness.viewModel.uiState.value.isImporting).isFalse()
        harness.viewModel.onSaveResultSeen()

        harness.leavePreview()
        advanceUntilIdle()
        assertThat(harness.trailSaver.failures.value).isEmpty()
        collector.cancel()
    }

    @Test
    fun howASaveEndedIsSaidElsewhereIfThePreviewClosesBeforeTheHikerSawIt() = runTest {
        val failing = createHarness()
        advanceUntilIdle()
        failing.hikeRepo.nextCommunityImportFailure = IOException("disk full")
        failing.viewModel.onImport()
        advanceUntilIdle()
        // The preview has the result, and closes before drawing it.
        failing.leavePreview()
        advanceUntilIdle()
        assertThat(failing.trailSaver.failures.value.map { it.title }).containsExactly(failing.trail.title)

        val saving = createHarness()
        advanceUntilIdle()
        saving.viewModel.onImport()
        advanceUntilIdle()
        saving.leavePreview()
        advanceUntilIdle()
        assertThat(saving.landings.landed.map { it.id })
            .containsExactly(saving.hikeRepo.hikes.first().single().id)
    }

    @Test
    fun leavingBeforeAnyPhotoIsPickedStillOwesTheHikeThePhotosWithoutWaitingForThem() = runTest {
        val releasePick = CompletableDeferred<Unit>()
        val harness = createHarness(configureCommons = {
            reportsLandings = true
            beforeTrailPick = { releasePick.await() }
            afterLanding = { awaitCancellation() }
        })
        runCurrent()
        harness.viewModel.onImport()
        runCurrent()

        harness.leavePreview()
        runCurrent()
        assertThat(harness.hikeRepo.hikes.first()).isEmpty()
        releasePick.complete(Unit)
        runCurrent()

        val saved = harness.hikeRepo.hikes.first().single()
        val photoCount = harness.hikeRepo.observeHike(saved.id).first()!!.photos.size
        val owedCount = harness.hikeRepo.observeMissingCommunityPhotoCount(saved.id).first()
        assertThat(photoCount + owedCount).isEqualTo(2)
        assertThat(owedCount).isAtLeast(1)
        // A preview that has closed draws nothing on the map any more.
        assertThat(harness.photosOverlayState.claimFor(CommunityTrailPreviewRoute(harness.trail.listingId))).isNull()
    }

    @Test
    fun aSearchThatNeverPicksAPhotoDoesNotHoldTheSaveOnceTheHikerLeft() = runTest {
        val harness = createHarness(configureCommons = { beforeTrailPick = { awaitCancellation() } })
        advanceUntilIdle()
        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.hikeRepo.hikes.first()).isEmpty()

        harness.leavePreview()
        advanceUntilIdle()

        val saved = harness.hikeRepo.hikes.first().single()
        assertThat(harness.hikeRepo.observeMissingCommunityPhotoCount(saved.id).first()).isEqualTo(0)
        assertThat(harness.landings.landed.map { it.id }).containsExactly(saved.id)
    }

    @Test
    fun thePreviewsPhotoFolderLivesUntilTheSaveEndsAndGoesHoweverItEnds() = runTest {
        val endings = mapOf<String, (PreviewTestHarness) -> Unit>(
            "success" to { it.hikeRepo.communityImportGate?.complete(Unit) },
            "failure" to {
                it.hikeRepo.nextCommunityImportFailure = IOException("disk full")
                it.hikeRepo.communityImportGate?.complete(Unit)
            },
            "cancellation" to { it.saverScope.cancel() }
        )
        for ((name, end) in endings) {
            val harness = createHarness(
                configureCommons = { stagedTrailPhotoBytes = CommunityTestFixtures.TINY_JPEG_BYTES }
            )
            advanceUntilIdle()
            harness.hikeRepo.communityImportGate = CompletableDeferred()
            val folder = harness.stagedPhotoFolder()
            harness.viewModel.onImport()
            advanceUntilIdle()

            harness.leavePreview()
            advanceUntilIdle()
            assertWithMessage(name).that(folder.list().orEmpty().toList()).hasSize(2)
            assertWithMessage(name).that(harness.stagingManager.isInUse(folder)).isTrue()

            end(harness)
            advanceUntilIdle()
            assertWithMessage(name).that(folder.exists()).isFalse()
            assertWithMessage(name).that(harness.stagingManager.isInUse(folder)).isFalse()
            val photoCounts = harness.hikeRepo.hikes.first()
                .map { harness.hikeRepo.observeHike(it.id).first()!!.photos.size }
            assertWithMessage(name).that(photoCounts).isEqualTo(if (name == "success") listOf(2) else emptyList<Int>())
        }
    }

    @Test
    fun aSweepOfAnEarlierProcesssPhotosLeavesThoseOfAPreviewAndOfASaveGoingOnBehindIt() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val leftBehind = CommunityStagingManager(context, mainDispatcherRule.testDispatcher)
            .createVisitDirectory("preview")
        val harness = createHarness(
            configureCommons = { stagedTrailPhotoBytes = CommunityTestFixtures.TINY_JPEG_BYTES }
        )
        advanceUntilIdle()
        harness.hikeRepo.communityImportGate = CompletableDeferred()
        val savedFolder = harness.stagedPhotoFolder()
        harness.viewModel.onImport()
        advanceUntilIdle()
        harness.leavePreview()
        advanceUntilIdle()
        val openFolder = harness.stagingManager.createVisitDirectory("preview")

        harness.stagingManager.sweepAbandoned()

        assertThat(leftBehind.exists()).isFalse()
        assertThat(openFolder.exists()).isTrue()
        assertThat(savedFolder.list().orEmpty().toList()).hasSize(2)

        harness.hikeRepo.communityImportGate?.complete(Unit)
        advanceUntilIdle()
        val saved = harness.hikeRepo.hikes.first().single()
        assertThat(harness.hikeRepo.observeHike(saved.id).first()!!.photos).hasSize(2)
        assertThat(savedFolder.exists()).isFalse()
    }

    @Test
    fun aSavedHikeDoesNotOpenOnceTheHikerChoseSomethingElseOverThePreview() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.hikeRepo.communityImportGate = CompletableDeferred()

        // A photo opened over the preview while the save runs.
        harness.viewModel.onImport()
        advanceUntilIdle()
        harness.landings.gate.noteChoice()
        harness.hikeRepo.communityImportGate?.complete(Unit)
        advanceUntilIdle()

        val saved = harness.hikeRepo.hikes.first().single()
        assertThat(harness.viewModel.uiState.value.isSaved).isTrue()
        assertThat(harness.viewModel.uiState.value.pendingOpenHikeId).isNull()
        assertThat(harness.landings.landed.map { it.id }).containsExactly(saved.id)

        // Asked for by its button, it opens.
        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.pendingOpenHikeId).isEqualTo(saved.id)
        assertThat(harness.viewModel.onOpeningSavedHike()).isTrue()
        collector.cancel()
    }

    @Test
    fun aLinkOpenedJustBeforeTheSavedHikeWouldOpenKeepsTheMap() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.viewModel.onImport()
        advanceUntilIdle()
        val savedId = checkNotNull(harness.viewModel.uiState.value.pendingOpenHikeId)

        harness.landings.gate.noteChoice()

        assertThat(harness.viewModel.onOpeningSavedHike()).isFalse()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.pendingOpenHikeId).isNull()
        assertThat(harness.landings.landed.map { it.id }).containsExactly(savedId)
        collector.cancel()
    }

    @Test
    fun aSecondPreviewOfATrailBeingSavedShowsThatSaveAndStartsNoOther() = runTest {
        val first = createHarness()
        advanceUntilIdle()
        first.hikeRepo.communityImportGate = CompletableDeferred()
        first.viewModel.onImport()
        first.viewModel.onImport()
        advanceUntilIdle()
        first.leavePreview()

        val second = createHarness(
            hikeRepo = first.hikeRepo,
            landings = first.landings,
            trailSaver = first.trailSaver
        )
        val collector = backgroundScope.launch { second.viewModel.uiState.collect {} }
        advanceUntilIdle()
        assertThat(second.viewModel.uiState.value.isImporting).isTrue()
        second.viewModel.onImport()
        advanceUntilIdle()

        first.hikeRepo.communityImportGate?.complete(Unit)
        advanceUntilIdle()

        val saved = first.hikeRepo.hikes.first().single()
        assertThat(second.viewModel.uiState.value.isImporting).isFalse()
        assertThat(second.viewModel.uiState.value.existingHikeId).isEqualTo(saved.id)
        // A save of its own would end here by opening the hike.
        assertThat(second.viewModel.uiState.value.pendingOpenHikeId).isNull()
        assertThat(first.landings.landed.map { it.id }).containsExactly(saved.id)
        collector.cancel()
    }

    @Test
    fun reopeningASavedTrailStillOffersThePhotosAnEarlierVisitMissed() = runTest {
        val trail = CommunityTestFixtures.almbachklammTrail()
        val savedId = HikeId("saved-trail")
        val hikeRepo = FakeHikeRepository(
            listOf(
                Hike(
                    id = savedId,
                    title = trail.title,
                    distanceMeters = 3_000.0,
                    dateEpochMillis = 1_780_000_000_000L,
                    route = trail.route,
                    importedFromListingId = trail.listingId
                )
            )
        ).apply { seedOwedCommunityPhotos(savedId, CommunityTestFixtures.sampleCommonsPhotos()) }
        val harness = createHarness(hikeRepo)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.existingHikeId).isEqualTo(savedId)
        assertThat(harness.viewModel.uiState.value.missingPhotoCount).isEqualTo(2)

        harness.viewModel.onRetryFailedPhotos()
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.missingPhotoCount).isEqualTo(0)
        assertThat(hikeRepo.observeHike(savedId).first()!!.photos).hasSize(2)

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.pendingOpenHikeId).isEqualTo(savedId)
        collector.cancel()
    }

    @Test
    fun directPreviewThatCouldNotAskSaysWhyAndLoadsOnRetry() = runTest {
        val harness = createHarness(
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
        val harness = createHarness(communityOverlayState = overlayState, searchBeforePreview = true)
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
        val harness = createHarness(
            curatedTrailSource = curatedSource,
            communityOverlayState = overlayState,
            startBrowsingBeforePreview = true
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
        val harness = createHarness(
            curatedTrailSource = curatedSource,
            communityOverlayState = overlayState,
            startBrowsingBeforePreview = true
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

    private fun createHarness(
        hikeRepo: FakeHikeRepository = FakeHikeRepository(),
        curatedTrailSource: FakeCuratedTrailSource? = null,
        communityOverlayState: CommunityOverlayState = CommunityOverlayState(),
        startBrowsingBeforePreview: Boolean = false,
        searchBeforePreview: Boolean = false,
        landings: FakeHikeLandings = FakeHikeLandings(),
        saverScope: CoroutineScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.testDispatcher),
        trailSaver: CommunityTrailSaver = CommunityTrailSaver(hikeRepo, landings, saverScope),
        configureCommons: FakeCommonsPhotoSource.() -> Unit = {}
    ): PreviewTestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trail = CommunityTestFixtures.almbachklammTrail()
        val curatedSource = curatedTrailSource ?: FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(listOf(trail)),
            byRelationId = mapOf(trail.relationId to trail)
        )
        val commonsSource = FakeCommonsPhotoSource(trailPhotos = samplePhotosOnDisk()).apply(configureCommons)
        val highlightState = RouteHighlightState()
        val photosOverlayState = TrailPhotosOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = createSessionStore(
            context = context,
            trail = trail,
            curatedSource = curatedSource,
            commonsSource = commonsSource,
            communityOverlayState = communityOverlayState,
            sessionScope = sessionScope
        )
        if (searchBeforePreview) {
            sessionStore.searchTitlesNow(trail.title)
            sessionScope.runCurrent()
            assertThat(sessionStore.matchingListings.value.single().id).isEqualTo(trail.listingId)
        }
        if (startBrowsingBeforePreview) {
            sessionStore.startBrowsing()
            sessionScope.advanceUntilIdle()
        }
        val stagingManager = CommunityStagingManager(context, mainDispatcherRule.testDispatcher)
        val viewModel = CommunityTrailPreviewViewModel(
            listingId = trail.listingId,
            context = context,
            sessionStore = sessionStore,
            curatedTrailSource = curatedSource,
            commonsPhotoSource = commonsSource,
            stagingManager = stagingManager,
            hikeRepository = hikeRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            routeElevationSource = FakeRouteElevationSource(cannedHeights = listOf(560.0, 620.0, 710.0, 640.0, 565.0)),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = highlightState,
            trailPhotosOverlayState = photosOverlayState,
            trailSaver = trailSaver,
            applicationScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.testDispatcher),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            ioDispatcher = mainDispatcherRule.testDispatcher
        )
        return PreviewTestHarness(
            trail,
            curatedSource,
            hikeRepo,
            highlightState,
            photosOverlayState,
            sessionScope,
            sessionStore,
            stagingManager,
            landings,
            saverScope,
            trailSaver,
            viewModel
        )
    }

    private fun createSessionStore(
        context: Context,
        trail: app.openhikes.core.model.CuratedTrail,
        curatedSource: FakeCuratedTrailSource,
        commonsSource: FakeCommonsPhotoSource,
        communityOverlayState: CommunityOverlayState,
        sessionScope: TestScope
    ): CommunitySessionStore = CommunitySessionStore(
        context = context,
        curatedTrailSource = curatedSource,
        commonsPhotoSource = commonsSource,
        stopPlaceSearchSource = emptyStopPlaceSearchSource(),
        stagingManager = CommunityStagingManager(context, mainDispatcherRule.testDispatcher),
        mapCameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = trail.pinCoordinate, zoom = 12.5))
        },
        communityOverlayState = communityOverlayState,
        applicationScope = sessionScope.backgroundScope,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private data class PreviewTestHarness(
        val trail: app.openhikes.core.model.CuratedTrail,
        val curatedSource: FakeCuratedTrailSource,
        val hikeRepo: FakeHikeRepository,
        val highlightState: RouteHighlightState,
        val photosOverlayState: TrailPhotosOverlayState,
        val sessionScope: TestScope,
        val sessionStore: CommunitySessionStore,
        val stagingManager: CommunityStagingManager,
        val landings: FakeHikeLandings,
        val saverScope: CoroutineScope,
        val trailSaver: CommunityTrailSaver,
        val viewModel: CommunityTrailPreviewViewModel
    ) {
        /** Where this visit's photos were staged. */
        fun stagedPhotoFolder(): File =
            checkNotNull(File(sessionStore.photosForOwner(trail.listingId).first().localFilePath!!).parentFile)

        /** Back, Close, a new search or another trail: the preview leaves the back stack. */
        fun leavePreview() = ViewModelStore().apply { put("preview", viewModel) }.clear()
    }
}

private fun samplePhotosOnDisk(): List<CommonsTrailPhoto> {
    val stagedPhoto = File.createTempFile("commons-preview-test-", ".jpg").apply {
        writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES)
        deleteOnExit()
    }
    return CommunityTestFixtures.sampleCommonsPhotos(localFilePath = stagedPhoto.absolutePath)
}

private fun emptyStopPlaceSearchSource(): StopPlaceSearchSource = object : StopPlaceSearchSource {
    override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer =
        TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)

    override suspend fun reverseName(coordinate: GeoCoordinate): String? = null
    override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = null
}
