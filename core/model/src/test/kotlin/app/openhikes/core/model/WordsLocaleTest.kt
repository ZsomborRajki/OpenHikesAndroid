package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class WordsLocaleTest {
    @Test
    fun aLanguageTheAppShipsIsUsedAsAsked() {
        for (tag in listOf("de-DE", "pt-BR", "sv-SE", "ja-JP", "en-GB")) {
            val locale = Locale.forLanguageTag(tag)
            assertThat(WordsLocale.of(locale)).isSameInstanceAs(locale)
        }
    }

    @Test
    fun aPhoneLanguageTheAppDoesNotShipUsesEnglishInItsRegion() {
        assertThat(WordsLocale.of(Locale.forLanguageTag("fi-FI"))).isEqualTo(Locale.forLanguageTag("en-FI"))
        assertThat(WordsLocale.of(Locale.forLanguageTag("da"))).isEqualTo(Locale.ENGLISH)
    }
}
