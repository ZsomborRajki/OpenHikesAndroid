package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import org.junit.Test

/**
 * Runs on the JDK's collation rules, where Android has ICU's. The two differ on spaces and
 * punctuation, so nothing here hangs on those.
 */
class NameOrderTest {
    @Test
    fun numbersCompareByValueInEveryLanguage() {
        val ascending = listOf("Track 1", "Track 2", "Track ٣", "Track 1️⃣0️⃣", "Track 11", "Track 100", "Track two")
        for (language in listOf("en", "pl", "cs", "tr", "ja", "th", "hi", "ar", "zh-CN")) {
            assertWithMessage(language)
                .that(ascending.reversed().sortedWith(NameOrder(Locale.forLanguageTag(language))))
                .containsExactlyElementsIn(ascending).inOrder()
        }
    }

    @Test
    fun spellingsOfOneNameAreEqual() {
        val german = NameOrder(Locale.GERMAN)
        for (spelling in listOf("GROSSER ARBER", "GROẞER ARBER", "Grosser Arber", "Ｇｒｏßer Arber")) {
            assertWithMessage(spelling).that(german.compare("Großer Arber", spelling)).isEqualTo(0)
        }
        assertThat(NameOrder(Locale.ENGLISH).compare("Écrins", "e\u0301crins")).isEqualTo(0)
        assertThat(NameOrder(Locale.forLanguageTag("el")).compare("Κως", "ΚΩΣ")).isEqualTo(0)
    }

    @Test
    fun anAccentCountsOnlyWhereItMakesALetter() {
        assertThat(NameOrder(Locale.ENGLISH).compare("Are", "Åre")).isEqualTo(0)
        assertThat(NameOrder(Locale.forLanguageTag("sv")).compare("Zinkgruvan", "Åre")).isLessThan(0)
    }
}
