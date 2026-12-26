package app.openhikes.core.common

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapPlaceSuggestion
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class TownPlaceQueryTest {
    @Test
    fun movesTheWholeTownAndKeepsTheHikersSpellingOfBothNames() {
        assertThat(TownPlaceQuery.from("New York, Central Park", "New York")?.alternate)
            .isEqualTo("Central Park New York")
        assertThat(TownPlaceQuery.from("sao  PAULO，Museu do Ipiranga", "São Paulo", Locale.US)?.alternate)
            .isEqualTo("Museu do Ipiranga sao PAULO")
        assertThat(TownPlaceQuery.from("Vásár tér, Budapest", "Budapest")?.alternate)
            .isEqualTo("Budapest Vásár tér")
    }

    @Test
    fun requiresAWholeTownAtOneEndAndANameAtTheOther() {
        assertThat(TownPlaceQuery.from("New York Central", null)).isNull()
        assertThat(TownPlaceQuery.from("New York Central", "York")).isNull()
        assertThat(TownPlaceQuery.from("Yorkshire Dales", "York")).isNull()
        assertThat(TownPlaceQuery.from("New York", "New York")).isNull()
        assertThat(TownPlaceQuery.from("Budapest, Budapest", "Budapest")).isNull()
        assertThat(TownPlaceQuery.from("Harrachov 213", "Harrachov")).isNull()
        assertThat(TownPlaceQuery.from("Budapest, ", "Budapest")).isNull()
    }

    @Test
    fun checksEveryWordAcrossNameAndAddressIncludingAnUnfinishedWord() {
        val query = requireNotNull(TownPlaceQuery.from("Budapest vasar te", "Budapest"))

        assertThat(query.matches(place("Vásár tér"), "Budapest")).isTrue()
        assertThat(query.matches(place("Market", "Budapest, Vásár tér 3"), "Budapest")).isTrue()
        assertThat(query.matches(place("Vásár utca"), "Budapest")).isFalse()
        assertThat(query.matches(place("Vásár tér"), "Szentendre")).isFalse()
        assertThat(query.matches(place("Vásár tér"), null)).isFalse()
    }

    @Test
    fun aTownCanBePartOfALandmarksOwnName() {
        val search = requireNotNull(TownPlaceQuery.from("New York, New York Public Library", "New York"))

        assertThat(search.matches(place("New York Public Library", "New York, NY"), "New York")).isTrue()
        assertThat(search.matches(place("Public Library", "New York, NY"), "New York")).isFalse()
        assertThat(search.matchesRegion(place("Public Library"), "New York", "New York")).isFalse()
        assertThat(search.matches(place("New York", "New York, NY"), "New York")).isFalse()
    }

    @Test
    fun onlyACompleteRegionNameForTheSameLocalityOverridesTheMap() {
        val search = requireNotNull(TownPlaceQuery.from("New Mexico, Las Vegas", "Las Vegas"))

        assertThat(search.matchesRegion(place("Las Vegas"), "Las Vegas", "New Mexico", "US")).isTrue()
        assertThat(search.matchesRegion(place("Las Vegas"), "Santa Fe", "New Mexico", "US")).isFalse()
        assertThat(search.matchesRegion(place("Las Vegas"), "Las Vegas", "Mexico", "New Zealand")).isFalse()
        val street = requireNotNull(TownPlaceQuery.from("Springfield Main", "Springfield"))
        assertThat(street.matchesRegion(place("Main"), "Springfield", "Maine")).isFalse()
    }

    @Test
    fun aCompoundQueryNeedsContiguousRegionWordsAndTheRemainingPlaceWords() {
        val search = requireNotNull(TownPlaceQuery.from("Las Vegas New Mexico Old Town", "Las Vegas"))
        val split = requireNotNull(TownPlaceQuery.from("Las Vegas New Old Mexico Town", "Las Vegas"))

        assertThat(search.matchesRegion(place("Old Town"), "Las Vegas", "New Mexico")).isTrue()
        assertThat(search.matchesRegion(place("Old Mill"), "Las Vegas", "New Mexico")).isFalse()
        assertThat(split.matchesRegion(place("Old Town"), "Las Vegas", "New Mexico")).isFalse()
    }

    @Test
    fun theTownDoesNotCountAsThePlaceInIt() {
        val search = requireNotNull(TownPlaceQuery.from("Budapest Buda", "Budapest"))

        assertThat(search.matches(place("Budapest", "Budapest, Hungary"), "Budapest")).isFalse()
        assertThat(search.matches(place("Buda Castle", "Budapest, Hungary"), "Budapest")).isTrue()
    }

    private fun place(title: String, subtitle: String = "") = MapPlaceSuggestion(
        id = "test",
        title = title,
        subtitle = subtitle,
        coordinate = GeoCoordinate(47.50, 19.05)
    )
}
