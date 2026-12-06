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
    fun returnsEmptyForBlankQueryAndNullRankForEmptyKey() {
        assertThat(HikeNameMatch.rankedIndices(listOf("Ridge Loop"), "   \n", Locale.US)).isEmpty()
        assertThat(HikeNameMatch.rank(nameKey = "ridge loop", queryKey = "")).isNull()
    }
}
