package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class HikeSearchTest {
    @Test
    fun prefixMatchesRankFirst() {
        val hikes = listOf(
            sampleHike("h1", "Zermatt Ridge"),
            sampleHike("h2", "Ridge Loop"),
            sampleHike("h3", "High Ridge Traverse"),
            sampleHike("h4", "Valley Floor")
        )
        val search = HikeSearch()

        val matches = search.rankedHikes("ridge", hikes, Locale.US).map { it.displayTitle }
        assertThat(matches).containsExactly("Ridge Loop", "High Ridge Traverse", "Zermatt Ridge").inOrder()
    }

    @Test
    fun matchingIsCaseAndDiacriticInsensitive() {
        val hikes = listOf(
            sampleHike("h1", "ZÜRICHBERG"),
            sampleHike("h2", "zürichberg trail"),
            sampleHike("h3", "Zurichberg Alt")
        )
        val search = HikeSearch()

        val matches = search.rankedHikes("ZURICH", hikes, Locale.US).map { it.displayTitle }
        assertThat(matches).containsExactly("ZÜRICHBERG", "Zurichberg Alt", "zürichberg trail").inOrder()
    }

    @Test
    fun blankQueryMatchesNothingWithoutRunningRankingPass() {
        val hikes = listOf(sampleHike("h1", "Ridge Loop"))
        val search = HikeSearch()

        assertThat(search.rankedHikes("", hikes, Locale.US)).isEmpty()
        assertThat(search.rankedHikes("   \n\t", hikes, Locale.US)).isEmpty()
        assertThat(search.rankingPasses).isEqualTo(0)
    }

    @Test
    fun repeatedPassesReuseMemoizedRanking() {
        val hikes = listOf(
            sampleHike("h1", "Ridge Loop"),
            sampleHike("h2", "Valley Floor"),
            sampleHike("h3", "Ridgeway")
        )
        val search = HikeSearch()

        val first = search.rankedHikes("ridge", hikes, Locale.US).map { it.displayTitle }
        repeat(20) { _ ->
            assertThat(search.rankedHikes("ridge", hikes, Locale.US).map(HikeSummary::displayTitle))
                .isEqualTo(first)
        }
        assertThat(search.rankingPasses).isEqualTo(1)

        search.rankedHikes(" ridge ", hikes, Locale.US)
        assertThat(search.rankingPasses).isEqualTo(1)
    }

    @Test
    fun queryChangeInvalidatesCache() {
        val hikes = listOf(sampleHike("h1", "Ridge Loop"), sampleHike("h2", "Valley Floor"))
        val search = HikeSearch()

        assertThat(search.rankedHikes("r", hikes, Locale.US)).hasSize(2)
        assertThat(search.rankedHikes("ri", hikes, Locale.US).map { it.displayTitle }).containsExactly("Ridge Loop")
        assertThat(search.rankingPasses).isEqualTo(2)
    }

    @Test
    fun renameInvalidatesCacheAndSearchesOnlyDisplayTitle() {
        val original = listOf(
            sampleHike("h1", "Zermatt Ridge"),
            sampleHike("h2", "Valley Floor")
        )
        val search = HikeSearch()

        assertThat(search.rankedHikes("ridge", original, Locale.US).map { it.displayTitle })
            .containsExactly("Zermatt Ridge")

        val renamed = listOf(
            original[0].copy(customName = "Sunrise Walk"),
            original[1].copy(customName = "Ridgeback")
        )
        assertThat(search.rankedHikes("ridge", renamed, Locale.US).map { it.displayTitle })
            .containsExactly("Ridgeback")
        assertThat(search.rankedHikes("sunrise", renamed, Locale.US).map { it.displayTitle })
            .containsExactly("Sunrise Walk")
        assertThat(search.rankedHikes("zermatt", renamed, Locale.US)).isEmpty()
        assertThat(search.rankingPasses).isEqualTo(4)
    }

    @Test
    fun identityAndClearInvalidateCache() {
        val original = listOf(sampleHike("h1", "Ridge Loop"))
        val replacement = listOf(sampleHike("h2", "Ridge Loop"))
        val search = HikeSearch()

        assertThat(search.rankedHikes("ridge", original, Locale.US).first().id).isEqualTo(HikeId("h1"))
        assertThat(search.rankedHikes("ridge", replacement, Locale.US).first().id).isEqualTo(HikeId("h2"))
        assertThat(search.rankingPasses).isEqualTo(2)

        assertThat(search.rankedHikes("", replacement, Locale.US)).isEmpty()
        assertThat(search.rankedHikes("ridge", replacement, Locale.US)).hasSize(1)
        assertThat(search.rankingPasses).isEqualTo(3)

        search.clear()
        assertThat(search.rankedHikes("ridge", replacement, Locale.US)).hasSize(1)
        assertThat(search.rankingPasses).isEqualTo(4)
    }

    @Test
    fun cacheHitResolvesLatestHikeSummariesWithoutReRanking() {
        val draft = listOf(
            sampleHike("h1", "Ridge Loop", distanceMeters = 0.0),
            sampleHike("h2", "Zermatt Ridge", distanceMeters = 2_000.0)
        )
        val search = HikeSearch()

        val initialMatches = search.rankedHikes("ridge", draft, Locale.US)
        assertThat(initialMatches.map(HikeSummary::distanceMeters)).containsExactly(0.0, 2_000.0).inOrder()
        assertThat(search.rankingPasses).isEqualTo(1)

        val saved = listOf(
            draft[0].copy(distanceMeters = 5_000.0),
            draft[1].copy(distanceMeters = 2_500.0)
        )
        val updatedMatches = search.rankedHikes("ridge", saved, Locale.US)
        assertThat(search.rankingPasses).isEqualTo(1)
        assertThat(updatedMatches.map(HikeSummary::id)).containsExactly(HikeId("h1"), HikeId("h2")).inOrder()
        assertThat(updatedMatches.map(HikeSummary::distanceMeters)).containsExactly(5_000.0, 2_500.0).inOrder()
    }

    private fun sampleHike(id: String, title: String, distanceMeters: Double = 5_000.0): HikeSummary = HikeSummary(
        id = HikeId(id),
        title = title,
        distanceMeters = distanceMeters,
        dateEpochMillis = 1_767_225_600_000L
    )
}
