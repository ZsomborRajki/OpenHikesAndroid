package app.openhikes.feature.community

import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.CuratedTrailTitleAnswer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCuratedTrailSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityTitleSearchControllerTest {
    private val budapestRegion = CommunityMapRegion(
        center = GeoCoordinate(latitude = 47.497, longitude = 19.040),
        latitudeDelta = 0.08,
        longitudeDelta = 0.10
    )
    private val pilisRegion = CommunityMapRegion(
        center = GeoCoordinate(latitude = 47.750, longitude = 18.900),
        latitudeDelta = 0.10,
        longitudeDelta = 0.10
    )

    @Test
    fun carriesLatestSettledAreaAndDeduplicatesOnlyWhenBothWordsAndAreaMatch() = runTest {
        var currentRegion: CommunityMapRegion? = budapestRegion
        val source = FakeCuratedTrailSource(matchingTrails = listOf(CommunityTestFixtures.almbachklammTrail()))
        val controller = CommunityTitleSearchController(
            curatedTrailSource = source,
            areaProvider = { currentRegion?.let(CommunityQueryPolicy::titleSearchArea) },
            scope = backgroundScope
        )

        controller.searchNow("Almbach")
        runCurrent()
        controller.searchNow("almbach ")
        runCurrent()
        assertThat(source.requestedQueries).containsExactly("Almbach")
        assertThat(source.requestedTitleAreas).containsExactly(CommunityQueryPolicy.titleSearchArea(budapestRegion))
        assertThat(controller.listingById(CommunityTestFixtures.almbachklammTrail().listingId)).isNotNull()

        currentRegion = pilisRegion
        controller.searchNow("Almbach")
        runCurrent()
        assertThat(source.requestedQueries).containsExactly("Almbach", "Almbach")
        assertThat(source.requestedTitleAreas).containsExactly(
            CommunityQueryPolicy.titleSearchArea(budapestRegion),
            CommunityQueryPolicy.titleSearchArea(pilisRegion)
        ).inOrder()
    }

    @Test
    fun missedSquaresAllowsRetryingSameWordsUntilComplete() = runTest {
        val trail = CommunityTestFixtures.almbachklammTrail()
        val source = FakeCuratedTrailSource(matchingTrails = listOf(trail))
        source.titleAnswerProvider = { _, _, _ ->
            if (source.requestedQueries.size == 1) {
                CuratedTrailTitleAnswer(trails = emptyList(), isMissingSquares = true)
            } else {
                CuratedTrailTitleAnswer(trails = listOf(trail), isMissingSquares = false)
            }
        }
        val controller = CommunityTitleSearchController(
            curatedTrailSource = source,
            areaProvider = { CommunityQueryPolicy.titleSearchArea(budapestRegion) },
            scope = backgroundScope
        )

        controller.searchNow("Almbach")
        runCurrent()
        assertThat(controller.matchingListings.value).isEmpty()

        controller.searchNow("Almbach")
        runCurrent()
        controller.searchNow("Almbach")
        runCurrent()

        assertThat(source.requestedQueries).containsExactly("Almbach", "Almbach")
        assertThat(controller.matchingListings.value.map { it.title }).containsExactly(trail.title)
    }

    @Test
    fun editSynchronouslyClearsMatchesAndSearchNowFlushesPendingQuietPeriod() = runTest {
        val source = FakeCuratedTrailSource(
            matchingTrails = listOf(
                CommunityTestFixtures.almbachklammTrail(),
                CommunityTestFixtures.gruensteinTrail()
            )
        )
        val controller = CommunityTitleSearchController(
            curatedTrailSource = source,
            areaProvider = { CommunityQueryPolicy.titleSearchArea(budapestRegion) },
            scope = backgroundScope
        )

        controller.schedule("Almbach")
        advanceTimeBy(150L)
        runCurrent()
        assertThat(source.requestedQueries).isEmpty()

        controller.searchNow("Almbach")
        runCurrent()
        advanceTimeBy(500L)
        runCurrent()
        assertThat(source.requestedQueries).containsExactly("Almbach")
        assertThat(controller.matchingListings.value).hasSize(1)

        controller.prepare("Grün")
        assertThat(controller.matchingListings.value).isEmpty()
    }

    @Test
    fun beforeMapSettlesPassesNullArea() = runTest {
        val source = FakeCuratedTrailSource(matchingTrails = listOf(CommunityTestFixtures.almbachklammTrail()))
        val controller = CommunityTitleSearchController(
            curatedTrailSource = source,
            areaProvider = { null },
            scope = backgroundScope
        )

        controller.searchNow("Almbach")
        runCurrent()

        assertThat(source.requestedTitleAreas).containsExactly(null)
    }
}
