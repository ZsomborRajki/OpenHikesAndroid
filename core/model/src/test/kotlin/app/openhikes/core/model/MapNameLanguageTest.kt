package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapNameLanguageTest {
    @Test
    fun namesTheMapInTheAppLanguageWithoutItsRegion() {
        assertThat(MapNameLanguage.resolve(listOf("de-CH"))).isEqualTo("de")
        assertThat(MapNameLanguage.resolve(listOf("pt-BR"))).isEqualTo("pt")
        assertThat(MapNameLanguage.resolve(listOf("pt-PT"))).isEqualTo("pt")
        assertThat(MapNameLanguage.resolve(listOf("el"))).isEqualTo("el")
        assertThat(MapNameLanguage.resolve(listOf("sv-FI", "fi-FI"))).isEqualTo("sv")
        assertThat(MapNameLanguage.resolve(listOf("ja-JP", "ru-RU"))).isEqualTo("ja")
    }

    @Test
    fun fallsThroughToTheNextAppLanguageThenEnglish() {
        assertThat(MapNameLanguage.resolve(listOf("ko-KR", "ru-RU"))).isEqualTo("ru")
        assertThat(MapNameLanguage.resolve(listOf("ko-KR"))).isEqualTo("en")
        assertThat(MapNameLanguage.resolve(emptyList())).isEqualTo("en")
    }

    @Test
    fun nameKeyCarriesTheLanguage() {
        assertThat(MapNameLanguage.nameKey("uk")).isEqualTo("name:uk")
        assertThat(MapNameLanguage.nameKey("sv")).isEqualTo("name:sv")
        assertThat(MapNameLanguage.nameKey("ja")).isEqualTo("name:ja")
    }
}
