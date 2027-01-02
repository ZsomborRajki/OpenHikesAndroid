package app.openhikes.feature.places

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.model.WikipediaArticle
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SelectedAroundCardTest {
    private val held = hut(1, isAdded = true)
    private val foundAgain = hut(1)
    private val onlyFound = hut(2)
    private val later = photo("later", placeId = held.id, capturedAt = 2_000L)
    private val earlier = photo("earlier", placeId = held.id, capturedAt = 1_000L)
    private val elsewhere = photo("elsewhere", placeId = "h1:osm-node-9", capturedAt = 1_500L)

    @Test
    fun aPlaceTheHikeHoldsOpensAsTheHikesOwnWithItsPhotosInOrder() {
        val card = cardOf(held.id)

        assertThat(card?.row).isEqualTo(held)
        assertThat(card?.isOnHike).isTrue()
        assertThat(card?.photos).containsExactly(earlier, later).inOrder()
    }

    @Test
    fun aPlaceOnlyFoundOpensAsFoundWithoutPhotos() {
        val card = cardOf(onlyFound.id)

        assertThat(card?.row).isEqualTo(onlyFound)
        assertThat(card?.isOnHike).isFalse()
        assertThat(card?.photos).isEmpty()
    }

    @Test
    fun aFoundPlaceTheHikeAlreadyHoldsOpensAsTheHikesOwn() {
        assertThat(foundAgain.id).isNotEqualTo(held.id)

        val card = cardOf(foundAgain.id)

        assertThat(card?.row).isEqualTo(held)
        assertThat(card?.isOnHike).isTrue()
        assertThat(card?.photos).containsExactly(earlier, later).inOrder()
    }

    @Test
    fun aFoundPlaceBesideOneTheHikeHoldsOpensAsItself() {
        val spring = onlyFound.copy(place = onlyFound.place.copy(coordinate = held.place.coordinate))

        val card = cardOf(spring.id, found = listOf(spring))

        assertThat(card?.row).isEqualTo(spring)
        assertThat(card?.isOnHike).isFalse()
    }

    @Test
    fun noCardOpensWithoutAPlaceOrForOneThatIsGone() {
        assertThat(cardOf(null)).isNull()
        assertThat(cardOf("osm-node-9")).isNull()
    }

    @Test
    fun theWikidataLoadedLastShowsOnlyOnThePlaceItIsAbout() {
        val about = onlyFound.about("Q1")
        val article = WikipediaArticle(
            title = "Hut",
            extract = "A hut.",
            url = "https://example.org/Hut",
            language = "en"
        )
        val loaded = WikidataPlace(item = "Q1", article = article, photo = null)

        assertThat(cardOf(about.id, found = listOf(about), wikidata = loaded)?.wikidataPlace).isEqualTo(loaded)
        assertThat(cardOf(about.id, found = listOf(about), wikidata = loaded.copy(item = "Q2"))?.wikidataPlace).isNull()
        assertThat(cardOf(onlyFound.id, wikidata = loaded)?.wikidataPlace).isNull()
    }

    private fun cardOf(
        selectedId: String?,
        found: List<TrailPlaceRow> = listOf(foundAgain, onlyFound),
        wikidata: WikidataPlace? = null
    ): SelectedAroundCard? = SelectedAroundCard.of(
        selectedId = selectedId,
        heldRows = listOf(held),
        foundRows = found,
        wikidata = wikidata,
        hikePhotos = listOf(later, elsewhere, earlier)
    )

    private fun TrailPlaceRow.about(item: String): TrailPlaceRow =
        copy(place = place.copy(osm = place.osm?.copy(wikidata = item)))

    private fun photo(id: String, placeId: String, capturedAt: Long) =
        HikePhoto(id = id, hikeId = HikeId("h1"), capturedAtEpochMillis = capturedAt, placeId = placeId)
}
