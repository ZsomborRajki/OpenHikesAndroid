package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class HikeNameMatchTest {
    @Test
    fun foldsCaseDiacriticsAndWidth() {
        assertThat(HikeNameMatch.key("ZÜRICHBERG", Locale.US)).isEqualTo("zurichberg")
        assertThat(HikeNameMatch.key("Sisakvirág tanösvény", Locale.US)).isEqualTo("sisakvirag tanosveny")
        assertThat(HikeNameMatch.key("Ｔｈｕｍｓｅｅ", Locale.US)).isEqualTo("thumsee")
    }

    @Test
    fun matchesSharpSAndItsExpandedUppercaseSpellingInEitherDirection() {
        val names = listOf("Gipfeltour Großer Arber", "Großer Arber", "GROSSER ARBER", "GROẞER ARBER")
        for (query in listOf("GROSSER ARBER", "Großer Arber")) {
            assertThat(HikeNameMatch.rankedIndices(names, query, Locale.GERMAN))
                .containsExactly(1, 2, 3, 0)
                .inOrder()
        }
    }

    @Test
    fun keepsGreekPrefixMatchesAsSigmaMovesFromFinalToMedial() {
        val greek = Locale.forLanguageTag("el-GR")
        val query = "ΚΑΣΤΟΡΙΑ"
        for (length in 1..query.length) {
            assertThat(HikeNameMatch.rankedIndices(listOf("Καστοριά"), query.take(length), greek))
                .containsExactly(0)
        }
    }

    @Test
    fun ranksPrefixMatchesAheadOfContainsAndThenAlphabetically() {
        val names = listOf("Zermatt Ridge", "Ridge Loop", "High Ridge Traverse", "Valley Floor")
        val indices = HikeNameMatch.rankedIndices(names, "ridge", Locale.US)

        assertThat(indices.map { names[it] })
            .containsExactly("Ridge Loop", "High Ridge Traverse", "Zermatt Ridge")
            .inOrder()
    }

    @Test
    fun ordersEquallyRankedNamesByTheAlphabetOfTheHikersLanguage() {
        val inOrder = listOf("Lubań szlak", "Łysica szlak", "Morskie Oko szlak")
        val names = listOf("Szlak Łysica", "Szlak Lubań") + inOrder.reversed()

        assertThat(HikeNameMatch.rankedIndices(names, "szlak", Locale.forLanguageTag("pl")).map { names[it] })
            .containsExactlyElementsIn(listOf("Szlak Lubań", "Szlak Łysica") + inOrder).inOrder()
        // An accent still never keeps a name from being found.
        assertThat(HikeNameMatch.rankedIndices(listOf("Åre", "Abisko"), "a", Locale.forLanguageTag("sv")))
            .containsExactly(1, 0).inOrder()
    }

    @Test
    fun ordersNumbersInEquallyRankedNamesByValue() {
        val names = listOf("Stage 10", "Last Stage 3", "Stage 2", "Stage 02", "Stage 1")
        val indices = HikeNameMatch.rankedIndices(names, "stage", Locale.US)

        assertThat(indices.map { names[it] })
            .containsExactly("Stage 1", "Stage 2", "Stage 02", "Stage 10", "Last Stage 3")
            .inOrder()
    }

    @Test
    fun returnsEmptyForBlankQueryAndNullRankForEmptyKey() {
        assertThat(HikeNameMatch.rankedIndices(listOf("Ridge Loop"), "   \n", Locale.US)).isEmpty()
        assertThat(HikeNameMatch.rank(nameKey = "ridge loop", queryKey = "")).isNull()
    }

    @Test
    fun matchesTurkishPrefixesAcrossWidthsAndStylesBeforeRemovingAccents() {
        val turkish = Locale.forLanguageTag("tr-TR")
        val names = listOf("Izmir", "Ｉzmir", "𝐈zmir", "İzmir", "Ｉ\u0307zmir", "Ízmir", "I\u0301zmir")

        assertThat(HikeNameMatch.rankedIndices(names, "ız", turkish)).containsExactly(0, 1, 2).inOrder()
        assertThat(HikeNameMatch.rankedIndices(names, "iz", turkish)).containsExactly(3, 4, 5, 6).inOrder()
    }

    @Test
    fun preservesTurkishDottedICasing() {
        val turkish = Locale.forLanguageTag("tr-TR")

        assertThat(HikeNameMatch.key("İzmir Yolu", turkish)).isEqualTo("izmir yolu")
        assertThat(HikeNameMatch.key("I\u0307zmir Yolu", turkish)).isEqualTo("izmir yolu")
        assertThat(HikeNameMatch.rankedIndices(listOf("Ankara", "İzmir Yolu"), "izmir", turkish))
            .containsExactly(1)
        assertThat(HikeNameMatch.rankedIndices(listOf("İzmir Yolu"), "izmir", Locale.US))
            .containsExactly(0)
        assertThat(HikeNameMatch.key("İSTANBUL", turkish)).isEqualTo("istanbul")
        assertThat(HikeNameMatch.rankedIndices(listOf("Iğdır", "İğdir"), "ıgdır", turkish))
            .containsExactly(0)
    }
}
