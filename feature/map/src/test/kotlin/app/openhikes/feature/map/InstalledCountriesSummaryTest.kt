package app.openhikes.feature.map

import app.openhikes.core.ui.format.ResourceFormatterWords
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class InstalledCountriesSummaryTest {
    @Test
    fun theListIsStrungTogetherInTheLanguageOfTheWordsAroundIt() {
        assertThat(summary("de-DE")).isEqualTo("Austria, Italy und Slovenia")
        // Danish is not a language the app ships, so the app is in English there.
        assertThat(summary("da-DK")).startsWith("Austria, Italy")
        assertThat(summary("da-DK")).endsWith("and Slovenia")
    }

    private fun summary(languageTag: String): String = formatInstalledCountriesSummary(
        names = listOf("Austria", "Italy", "Slovenia"),
        installedByteCount = 1_000_000L,
        emptySummary = "",
        installedTemplate = { joined, _ -> joined },
        sizeWords = ResourceFormatterWords(RuntimeEnvironment.getApplication()),
        locale = Locale.forLanguageTag(languageTag)
    )
}
