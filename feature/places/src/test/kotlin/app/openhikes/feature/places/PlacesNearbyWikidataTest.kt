package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.WikidataFetchResult
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlacesNearbyWikidataTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aQueuedCardResolutionCannotRestartLookupAfterClose() = runTest {
        val hikeId = HikeId("rec-wiki-close")
        val here = GeoCoordinate(47.7188, 12.8311)
        val peak = heldOsmPlace(hikeId, "summit", "Peak", here, "Q101")
        val source = DeferredWikidataPlaceSource()
        source.enqueue("Q101")
        val viewModel = wikidataTestViewModel(hikeId, here, listOf(peak), source)
        viewModel.uiState.test {
            advanceUntilIdle()
            viewModel.onSelectPlace(peak.id)
            advanceUntilIdle()
            val pending = viewModel.cards.state.first()
            viewModel.onCloseCard()
            val stale = viewModel.cards.resolve(
                pending,
                listOf(TrailPlaceRow(peak)),
                emptyList(),
                emptyList(),
                emptySet()
            )
            advanceUntilIdle()
            assertThat(stale).isNull()
            assertThat(source.callsFor("Q101")).isEqualTo(1)
            assertThat(source.cancellationsFor("Q101")).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun restoredCardFollowsTheCorrectedItemOnceAndCancelsItWhenRemoved() = runTest {
        val hikeId = HikeId("rec-wiki-refresh")
        val here = GeoCoordinate(47.7188, 12.8311)
        val old = heldOsmPlace(hikeId, "summit", "Peak", here, "Q101")
        val corrected = old.copy(osm = old.osm?.copy(wikidata = "Q202"))
        val live = mutableListOf(corrected)
        val points = FakeTrailPointSource(live, listOf(old), nextOutage = PlaceSearchOutage.OFFLINE)
        val source = DeferredWikidataPlaceSource()
        val stale = source.enqueue("Q101", ignoreCancellation = true)
        source.enqueue("Q202")
        val saved = SavedStateHandle(mapOf("selectedPlaceId" to old.id))
        val viewModel = wikidataTestViewModel(hikeId, here, emptyList(), source, points, saved)
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(source.callsFor("Q101")).isEqualTo(1)
            points.nextOutage = null
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            assertThat(source.callsFor("Q202")).isEqualTo(1)
            stale.complete(WikidataFetchResult.Found(completeWikidataPlace("Q101", "Old", "Alice")))
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            assertThat(source.callsFor("Q202")).isEqualTo(1)
            assertThat(source.cancellationsFor("Q202")).isEqualTo(0)
            assertThat(expectMostRecentItem().selectedCard?.row?.place).isEqualTo(corrected)

            live[0] = corrected.copy(osm = corrected.osm?.copy(wikidata = null))
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            assertThat(source.cancellationsFor("Q202")).isEqualTo(1)
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isNull()
        }
    }

    @Test
    fun keepsSelectedPlaceArticleAndPhotoWhenEarlierLookupResolvesOrFailsLate() = runTest {
        val hikeId = HikeId("rec-wiki-race")
        val here = GeoCoordinate(47.7188, 12.8311)
        val p1 = heldOsmPlace(hikeId, id = "p-1", name = "First Peak", coordinate = here, wikidata = "Q101")
        val p2 = heldOsmPlace(hikeId, id = "p-2", name = "Second Peak", coordinate = here, wikidata = "Q202")
        val source = DeferredWikidataPlaceSource()
        val viewModel = wikidataTestViewModel(hikeId, here, listOf(p1, p2), source)
        val q1Place = completeWikidataPlace("Q101", "First Peak", "Alice")
        val q2Place = completeWikidataPlace("Q202", "Second Peak", "Bob")

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // Reverse-order completion: Q1 finishes after Q2, even if Q1 ignores cancellation.
            val q1Reply = source.enqueue("Q101", ignoreCancellation = true)
            val q2Reply = source.enqueue("Q202")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            viewModel.onSelectPlace(p2.id)
            q2Reply.complete(WikidataFetchResult.Found(q2Place))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(q2Place)

            q1Reply.complete(WikidataFetchResult.Found(q1Place))
            advanceUntilIdle()
            val afterLateQ1 = viewModel.uiState.value.selectedCard
            assertThat(afterLateQ1?.row?.id).isEqualTo(p2.id)
            assertThat(afterLateQ1?.wikidataPlace).isEqualTo(q2Place)
            assertThat(afterLateQ1?.wikidataPlace?.photo?.credit?.author).isEqualTo("Bob")
            assertThat(afterLateQ1?.wikidataPlace?.photo?.credit?.license?.name).isEqualTo("CC BY-SA 4.0")

            // Late failure from an earlier selection also leaves the active card populated.
            val p3 = heldOsmPlace(hikeId, id = "p-3", name = "Third Peak", coordinate = here, wikidata = "Q303")
            val q3Fail = source.enqueue("Q303", ignoreCancellation = true)
            val failureViewModel = wikidataTestViewModel(hikeId, here, listOf(p3, p2), source)
            failureViewModel.uiState.test {
                awaitItem()
                advanceUntilIdle()
                val q2Fresh = source.enqueue("Q202")
                failureViewModel.onSelectPlace(p3.id)
                runCurrent()
                failureViewModel.onSelectPlace(p2.id)
                q2Fresh.complete(WikidataFetchResult.Found(q2Place))
                advanceUntilIdle()
                assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(q2Place)

                q3Fail.complete(WikidataFetchResult.Failed("timeout"))
                advanceUntilIdle()
                assertThat(failureViewModel.uiState.value.selectedCard?.row?.id).isEqualTo(p2.id)
                assertThat(failureViewModel.uiState.value.selectedCard?.wikidataPlace).isEqualTo(q2Place)
                cancelAndIgnoreRemainingEvents()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun closingCardInvalidatesPendingLookupAndReopeningShowsCacheAndRetriesIncomplete() = runTest {
        val hikeId = HikeId("rec-wiki-reopen")
        val here = GeoCoordinate(47.7188, 12.8311)
        val p1 = heldOsmPlace(hikeId, id = "p-1", name = "First Peak", coordinate = here, wikidata = "Q101")
        val source = DeferredWikidataPlaceSource()
        val viewModel = wikidataTestViewModel(hikeId, here, listOf(p1), source)
        val partialQ1 = incompleteWikidataPlace("Q101", "First Peak")
        val completeQ1 = completeWikidataPlace("Q101", "First Peak", "Alice")

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // Closing the card cancels the in-flight lookup before its reply arrives.
            val abandoned = source.enqueue("Q101")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            viewModel.onCloseCard()
            runCurrent()
            assertThat(source.cancellationsFor("Q101")).isEqualTo(1)
            abandoned.complete(WikidataFetchResult.Failed("cancelled"))
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.selectedCard).isNull()

            // A closed request that ignores cancellation and finishes after the reopened one neither
            // clears the open card nor leaves a stale answer that stops the next reopen from retrying.
            val stale = source.enqueue("Q101", ignoreCancellation = true)
            val partialReply = source.enqueue("Q101")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            viewModel.onCloseCard()
            viewModel.onSelectPlace(p1.id)
            partialReply.complete(WikidataFetchResult.Found(partialQ1))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(partialQ1)
            stale.complete(WikidataFetchResult.Found(null))
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.selectedCard?.wikidataPlace).isEqualTo(partialQ1)

            viewModel.onCloseCard()
            advanceUntilIdle()
            val retryReply = source.enqueue("Q101")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(partialQ1)

            retryReply.complete(WikidataFetchResult.Found(completeQ1))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(completeQ1)

            // Reopening a complete cached place displays immediately with no extra source call.
            val callsBeforeCachedReopen = source.callsFor("Q101")
            viewModel.onCloseCard()
            advanceUntilIdle()
            viewModel.onSelectPlace(p1.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(completeQ1)
            assertThat(source.callsFor("Q101")).isEqualTo(callsBeforeCachedReopen)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun switchingToPlaceWithoutWikidataInvalidatesPendingLookup() = runTest {
        val hikeId = HikeId("rec-wiki-plain")
        val here = GeoCoordinate(47.7188, 12.8311)
        val p2 = heldOsmPlace(hikeId, id = "p-2", name = "Second Peak", coordinate = here, wikidata = "Q202")
        val plain = TrailPoint(id = "p-plain", hikeId = hikeId, coordinate = here, name = "Trailhead")
        val source = DeferredWikidataPlaceSource()
        val viewModel = wikidataTestViewModel(hikeId, here, listOf(p2, plain), source)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            val lateQ2 = source.enqueue("Q202")
            viewModel.onSelectPlace(p2.id)
            runCurrent()
            viewModel.onSelectPlace(plain.id)
            runCurrent()
            assertThat(source.cancellationsFor("Q202")).isEqualTo(1)
            lateQ2.complete(WikidataFetchResult.Found(completeWikidataPlace("Q202", "Second Peak", "Bob")))
            advanceUntilIdle()

            val plainCard = viewModel.uiState.value.selectedCard
            assertThat(plainCard?.row?.id).isEqualTo(plain.id)
            assertThat(plainCard?.wikidataPlace).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun heldOsmPlace(hikeId: HikeId, id: String, name: String, coordinate: GeoCoordinate, wikidata: String) =
        TrailPoint(
            id = id,
            hikeId = hikeId,
            coordinate = coordinate,
            name = name,
            symbol = TrailPlaceSymbol.SUMMIT.rawValue,
            osm = TrailPlaceOsm(elementType = "node", elementId = id.hashCode().toLong(), wikidata = wikidata)
        )

    private fun wikidataTestViewModel(
        hikeId: HikeId,
        here: GeoCoordinate,
        places: List<TrailPoint>,
        source: DeferredWikidataPlaceSource,
        points: FakeTrailPointSource = FakeTrailPointSource(placesList = emptyList()),
        savedState: SavedStateHandle = SavedStateHandle()
    ) = PlacesNearbyViewModel(
        savedState = savedState,
        rawHikeId = hikeId.value,
        initialLatitude = here.latitude,
        initialLongitude = here.longitude,
        hikeRepository = FakeHikeRepository(
            listOf(Hike(id = hikeId, title = "Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L, places = places))
        ),
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = FakeRecordingController(),
        trailPointSource = points,
        wikidataPlaceLookup = WikidataPlaceLookup(source),
        mapClaimCoordinator = MapClaimCoordinator(),
        mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) },
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        photoCaptureController = PhotoCaptureController()
    )
}
