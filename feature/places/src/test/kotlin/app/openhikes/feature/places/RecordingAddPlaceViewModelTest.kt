package app.openhikes.feature.places

import app.cash.turbine.test
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingAddPlaceViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun suggestsCloseMappedPlacesAndAddsPickedSuggestionToRecordingDraft() = runTest {
        val hikeId = HikeId("rec-1")
        val here = GeoCoordinate(47.71882, 12.83115) // right beside Thumsee Car Park & Viewpoint
        val repo = FakeHikeRepository(
            listOf(
                Hike(
                    id = hikeId,
                    title = "Recording",
                    distanceMeters = 0.0,
                    dateEpochMillis = 10_000L,
                    isRecording = true
                )
            )
        )
        val source = FakeTrailPointSource()
        val viewModel = RecordingAddPlaceViewModel(
            rawHikeId = hikeId.value,
            latitude = here.latitude,
            longitude = here.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailPointSource = source
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.suggestions.map { it.place.name }).contains("Thumsee Car Park")
            // Thumsee Kopf (~760 m away) is outside the 150 m suggestion radius.
            assertThat(loaded.suggestions.map { it.place.name }).doesNotContain("Thumsee Kopf")

            val picked = loaded.suggestions.first { it.place.name == "Thumsee Car Park" }.place
            viewModel.onPickSuggestion(picked)
            advanceUntilIdle()

            val afterPick = expectMostRecentItem()
            val persisted = repo.observeHike(hikeId).first()!!.places.single()
            assertThat(persisted.name).isEqualTo("Thumsee Car Park")
            assertThat(persisted.id).isNotEqualTo(picked.id)
            assertThat(afterPick.openedPlaceId).isEqualTo(persisted.id)
            // Still listed, now as the hike's, and without asking again.
            assertThat(source.searchCount).isEqualTo(1)
            assertThat(afterPick.suggestions.filter { it.isOnHike }.map { it.place.name })
                .containsExactly("Thumsee Car Park")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aMappedPlaceTheHikeHasIsListedAsItsOwnAndNotOfferedAgain() = runTest {
        val hikeId = HikeId("rec-held")
        val here = GeoCoordinate(47.724008, 12.829098)
        val hut = FakeTrailPointSource.SEEDED_THUMSEE_PLACES.single { it.name == "Lakeshore Hut" }
        val viewModel = RecordingAddPlaceViewModel(
            rawHikeId = hikeId.value,
            latitude = here.latitude,
            longitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(
                    Hike(
                        id = hikeId,
                        title = "Recording",
                        distanceMeters = 0.0,
                        dateEpochMillis = 10_000L,
                        places = listOf(hut.copy(id = "rec-held:osm-node-9100003", hikeId = hikeId))
                    )
                )
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailPointSource = FakeTrailPointSource(placesList = listOf(hut))
        )
        assertThat(viewModel.uiState.value.isSearching).isTrue()

        viewModel.uiState.test {
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.isSearching).isFalse()
            assertThat(loaded.suggestions.single().place.name).isEqualTo("Lakeshore Hut")
            assertThat(loaded.suggestions.single().isOnHike).isTrue()
            assertThat(loaded.offersPlace).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun offlineSuggestionsOfferEveryKindWhateverTheSearchFiltersHide() = runTest {
        val hikeId = HikeId("rec-offline")
        val here = GeoCoordinate(47.71882, 12.83115) // right beside Thumsee Car Park & Viewpoint
        val settings = FakeUserSettingsRepository()
        TrailPointQuery.searchableSymbols.filter { it != TrailPlaceSymbol.SUMMIT }.forEach { symbol ->
            settings.setPlaceSymbolVisible(symbol, visible = false)
        }
        val pointSource = FakeTrailPointSource(
            cachedList = FakeTrailPointSource.SEEDED_THUMSEE_PLACES,
            nextOutage = PlaceSearchOutage.OFFLINE
        )
        val viewModel = RecordingAddPlaceViewModel(
            rawHikeId = hikeId.value,
            latitude = here.latitude,
            longitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = hikeId, title = "Recording", distanceMeters = 0.0, dateEpochMillis = 10_000L))
            ),
            userSettingsRepository = settings,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailPointSource = pointSource
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val offline = expectMostRecentItem()
            assertThat(pointSource.lastCachedSymbols).isEqualTo(TrailPlaceSymbol.entries.toSet())
            assertThat(offline.suggestions.map { it.place.name }).contains("Thumsee Car Park")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun openingRetiresAddPlaceTipAndShowsThenRetiresPlacesNearbyTip() = runTest {
        val hikeId = HikeId("rec-tips")
        val tipsRepo = FakeFirstRunTipsRepository(initialEnabled = true)
        val viewModel = RecordingAddPlaceViewModel(
            rawHikeId = hikeId.value,
            latitude = null,
            longitude = null,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = tipsRepo,
            trailPointSource = FakeTrailPointSource()
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(tipsRepo.usedTips).contains(FirstRunTip.ADD_PLACE)
            assertThat(expectMostRecentItem().showPlacesNearbyTip).isTrue()

            viewModel.onOpenPlacesNearby()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showPlacesNearbyTip).isFalse()
            assertThat(tipsRepo.usedTips).contains(FirstRunTip.PLACES_NEARBY)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
