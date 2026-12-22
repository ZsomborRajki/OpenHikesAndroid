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
    fun ranksPrefixMatchesAheadOfContainsAndThenAlphabetically() {
        val names = listOf("Zermatt Ridge", "Ridge Loop", "High Ridge Traverse", "Valley Floor")
        val indices = HikeNameMatch.rankedIndices(names, "ridge", Locale.US)

        assertThat(indices.map { names[it] })
            .containsExactly("Ridge Loop", "High Ridge Traverse", "Zermatt Ridge")
            .inOrder()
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
    fun preservesTurkishDottedICasing() {
        val turkish = Locale.forLanguageTag("tr-TR")

        assertThat(HikeNameMatch.key("İzmir Yolu", turkish)).isEqualTo("izmir yolu")
        assertThat(HikeNameMatch.key("I\u0307zmir Yolu", turkish)).isEqualTo("izmir yolu")
        assertThat(HikeNameMatch.rankedIndices(listOf("Ankara", "İzmir Yolu"), "izmir", turkish))
            .containsExactly(1)
        assertThat(HikeNameMatch.rankedIndices(listOf("İzmir Yolu"), "izmir", Locale.US))
            .containsExactly(0)
        assertThat(HikeNameMatch.key("İSTANBUL", turkish)).isEqualTo("istanbul")
    }
}
