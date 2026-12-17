package app.openhikes.core.ui.format

import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CoordinateFormatterTest {
    private val words: CompassWords
        get() = ResourceFormatterWords(RuntimeEnvironment.getApplication())

    @Test
    fun englishWritesHemispheresAfterFiveDecimals() {
        assertThat(CoordinateFormatter.toDisplayText(GeoCoordinate(47.721, 12.825), words, Locale.US))
            .isEqualTo("47.72100° N, 12.82500° E")
        assertThat(CoordinateFormatter.toDisplayText(GeoCoordinate(-33.8568, -70.6483), words, Locale.US))
            .isEqualTo("33.85680° S, 70.64830° W")
    }

    @Test
    @Config(qualifiers = "ru")
    fun russianWritesItsOwnDigitsAndHemisphereLetters() {
        assertThat(
            CoordinateFormatter.toDisplayText(GeoCoordinate(47.721, -12.825), words, Locale.forLanguageTag("ru"))
        ).isEqualTo("47,72100° С, 12,82500° З")
    }

    @Test
    @Config(qualifiers = "hu")
    fun hungarianWritesTwoLetterWest() {
        assertThat(
            CoordinateFormatter.toDisplayText(GeoCoordinate(-1.0, -2.0), words, Locale.forLanguageTag("hu"))
        ).isEqualTo("1,00000° D, 2,00000° Ny")
    }

    @Test
    @Config(qualifiers = "fr")
    fun frenchWritesOForWestBesideItsDecimalCommas() {
        assertThat(
            CoordinateFormatter.toDisplayText(GeoCoordinate(47.721, -12.825), words, Locale.FRENCH)
        ).isEqualTo("47,72100° N, 12,82500° O")
    }

    @Test
    @Config(qualifiers = "de")
    fun germanWritesOForEast() {
        assertThat(
            CoordinateFormatter.toDisplayText(GeoCoordinate(47.721, 12.825), words, Locale.GERMAN)
        ).isEqualTo("47,72100° N, 12,82500° O")
    }
}
