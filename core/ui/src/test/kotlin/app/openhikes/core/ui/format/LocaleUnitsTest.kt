package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.time.ZoneOffset
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocaleUnitsTest {
    @Test
    fun aLanguageTheAppShipsIsUsedAsAsked() {
        val german = Locale.GERMANY
        assertThat(LocaleUnits.appLanguage(german)).isSameInstanceAs(german)
        assertThat(LocaleUnits.appLanguage(Locale.forLanguageTag("pt-BR")))
            .isEqualTo(Locale.forLanguageTag("pt-BR"))
    }

    @Test
    fun aPhoneLanguageTheAppDoesNotShipUsesEnglishInItsRegion() {
        val finnish = Locale.forLanguageTag("fi-FI")
        assertThat(LocaleUnits.appLanguage(finnish)).isEqualTo(Locale.forLanguageTag("en-FI"))
    }

    @Test
    fun aSwedishPhoneReadsSwedishFiguresBesideTheSwedishStrings() {
        val swedish = Locale.forLanguageTag("sv-SE")
        assertThat(LocaleUnits.appLanguage(swedish)).isSameInstanceAs(swedish)
        assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, swedish)).isEqualTo("1 meter")
        assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, swedish)).isEqualTo("5,4 km")
        assertThat(HikeMetricsFormatter.formatDuration(5400.0, swedish)).isEqualTo("1\u00A0tim 30\u00A0min")
        assertThat(HikeMetricsFormatter.formatSpokenDuration(5400.0, swedish)).isEqualTo("1 timme 30 minuter")
    }

    @Test
    fun japaneseTakesPrecedenceAndKeepsUnitsAndSpeechInJapanese() {
        val japanese = Locale.JAPAN
        assertThat(LocaleUnits.appLanguage(japanese)).isSameInstanceAs(japanese)
        assertThat(HikeMetricsFormatter.formatDistance(5_400.0, DistanceUnit.METRIC, japanese)).isEqualTo("5.4 km")
        assertThat(HikeMetricsFormatter.formatSpokenElevation(120.0, DistanceUnit.METRIC, japanese))
            .isEqualTo("120 メートル")
    }

    @Test
    fun aFinnishPhoneKeepsItsDecimalCommaBesideTheAppsEnglishWords() {
        val finnish = Locale.forLanguageTag("fi-FI")
        assertThat(HikeMetricsFormatter.formatDuration(5400.0, finnish)).isEqualTo("1h 30m")
        // English as the Finnish region writes it: international spelling, Finnish decimal comma.
        assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, finnish))
            .isEqualTo("1 metre")
        assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, finnish)).isEqualTo("5,4 km")
    }

    @Test
    fun unshippedLanguagesKeepTheirFiguresAndUseEnglishUnitWords() {
        val serbian = Locale.forLanguageTag("sr-RS")
        assertThat(HikeMetricsFormatter.formatDistance(5_400.0, DistanceUnit.METRIC, serbian)).isEqualTo("5,4 km")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(5_400.0, DistanceUnit.METRIC, serbian))
            .isEqualTo("5,4 kilometers")

        val arabic = Locale.forLanguageTag("ar-EG")
        assertThat(HikeMetricsFormatter.formatDistance(5_400.0, DistanceUnit.METRIC, arabic)).isEqualTo("٥٫٤ km")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(5_400.0, DistanceUnit.METRIC, arabic))
            .isEqualTo("٥٫٤ kilometers")
        assertThat(HikeMetricsFormatter.formatCount(1_250, arabic)).isEqualTo("١٬٢٥٠")
        assertThat(HikeMetricsFormatter.formatElapsed(3_754.0, arabic)).isEqualTo("١h ٢m")
        assertThat(HikeMetricsFormatter.formatSpokenElapsed(3_754.0, arabic)).isEqualTo("١ hour ٢ minutes")
        assertThat(HikeMetricsFormatter.formatPercent(0.25, arabic)).isEqualTo("٢٥٪\u061C")
        val afternoon = 1_781_535_900_000L // 2026-06-15 15:05 UTC
        assertThat(HikeMetricsFormatter.formatTimeOfDay(afternoon, arabic, ZoneOffset.UTC, is24Hour = true))
            .isEqualTo("١٥:٠٥")
        assertThat(
            HikeMetricsFormatter.formatTimeOfDay(afternoon, arabic, ZoneOffset.UTC, is24Hour = false)
                .replace('\u202F', ' ')
                .replace('\u00A0', ' ')
        ).isEqualTo("٣:٠٥ PM")
    }

    @Test
    fun fallbackDistancesKeepTheConfiguredGrouping() {
        val bulgarian = Locale.forLanguageTag("bg-BG")
        assertThat(HikeMetricsFormatter.formatDistance(1_234_000.0, DistanceUnit.METRIC, bulgarian))
            .isEqualTo("1234 km")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(1_234_000.0, DistanceUnit.METRIC, bulgarian))
            .isEqualTo("1234 kilometers")
    }

    @Test
    fun aHeightThatRoundsToZeroHasNoMinusSignInAnyLanguageTheAppShips() {
        for (locale in declaredLocales()) {
            for (unit in DistanceUnit.entries) {
                val formats = listOf<(Double) -> String>(
                    { HikeMetricsFormatter.formatElevation(it, unit, locale) },
                    { HikeMetricsFormatter.formatSpokenElevation(it, unit, locale) }
                )
                for (format in formats) {
                    assertWithMessage("$locale $unit").that(format(-0.1)).isEqualTo(format(0.0))
                    assertWithMessage("$locale $unit").that(format(0.0)).doesNotContainMatch(MINUS_SIGNS)
                    // The sign is the language's own, and stays on a height that is below zero.
                    assertWithMessage("$locale $unit").that(format(-12.0)).containsMatch(MINUS_SIGNS)
                }
            }
        }
    }

    @Test
    fun theShippedLanguagesAreTheOnesTheAppDeclares() {
        assertThat(LocaleUnits.SHIPPED_LANGUAGES)
            .containsExactlyElementsIn(declaredLocales().map { it.language }.toSet())
    }

    private fun declaredLocales(): List<Locale> {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }
        val config = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(root, "app/src/main/res/xml/locales_config.xml"))
        val nodes = config.getElementsByTagName("locale")
        return (0 until nodes.length)
            .map { Locale.forLanguageTag((nodes.item(it) as Element).getAttribute("android:name")) }
    }

    private companion object {
        /** The hyphen, and the minus sign proper that Swedish and Croatian write. */
        const val MINUS_SIGNS = "[-\u2212]"
    }
}
