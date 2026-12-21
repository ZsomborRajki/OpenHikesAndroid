package app.openhikes.core.ui.format

import android.os.LocaleList
import app.openhikes.core.model.DistanceUnit
import com.google.common.truth.Truth.assertThat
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
        assertThat(LocaleUnits.appLanguage(german, LocaleList(german))).isSameInstanceAs(german)
        assertThat(LocaleUnits.appLanguage(Locale.forLanguageTag("pt-BR"), LocaleList.getEmptyLocaleList()))
            .isEqualTo(Locale.forLanguageTag("pt-BR"))
    }

    @Test
    fun aPhoneLanguageTheAppDoesNotShipFollowsTheLanguageItsStringsFallBackTo() {
        val swedish = Locale.forLanguageTag("sv-SE")
        // Strings fall back to English with the Swedish region's spelling.
        assertThat(LocaleUnits.appLanguage(swedish, LocaleList(swedish))).isEqualTo(Locale.forLanguageTag("en-SE"))
        // Strings fall down the phone's list to German: so do the figures.
        assertThat(LocaleUnits.appLanguage(swedish, LocaleList(swedish, Locale.GERMANY)))
            .isEqualTo(Locale.forLanguageTag("de-SE"))
        // Portuguese keeps the country its strings were chosen for.
        val japanese = Locale.JAPAN
        assertThat(LocaleUnits.appLanguage(japanese, LocaleList(japanese, Locale.forLanguageTag("pt-PT"))))
            .isEqualTo(Locale.forLanguageTag("pt-PT"))
        // A changed phone list is read again.
        assertThat(LocaleUnits.appLanguage(swedish, LocaleList(swedish, Locale.FRANCE)))
            .isEqualTo(Locale.forLanguageTag("fr-SE"))
    }

    @Test
    fun aSwedishPhoneKeepsItsDecimalCommaBesideTheAppsEnglishWords() {
        val swedish = Locale.forLanguageTag("sv-SE")
        withPhoneLocale(swedish) {
            assertThat(HikeMetricsFormatter.formatDuration(5400.0, swedish)).isEqualTo("1h 30m")
            // English as the Swedish region writes it: international spelling, Swedish decimal comma.
            assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, swedish))
                .isEqualTo("1 metre")
            assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, swedish)).isEqualTo("5,4 km")
        }
    }

    @Test
    fun unshippedLanguagesKeepTheirFiguresAndUseEnglishUnitWords() {
        val serbian = Locale.forLanguageTag("sr-RS")
        withPhoneLocale(serbian) {
            assertThat(HikeMetricsFormatter.formatDistance(5_400.0, DistanceUnit.METRIC, serbian)).isEqualTo("5,4 km")
            assertThat(HikeMetricsFormatter.formatSpokenDistance(5_400.0, DistanceUnit.METRIC, serbian))
                .isEqualTo("5,4 kilometers")
        }

        val arabic = Locale.forLanguageTag("ar-EG")
        withPhoneLocale(arabic) {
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
    }

    @Test
    fun fallbackDistancesKeepTheConfiguredGrouping() {
        val bulgarian = Locale.forLanguageTag("bg-BG")
        withPhoneLocale(bulgarian) {
            assertThat(HikeMetricsFormatter.formatDistance(1_234_000.0, DistanceUnit.METRIC, bulgarian))
                .isEqualTo("1234 km")
            assertThat(HikeMetricsFormatter.formatSpokenDistance(1_234_000.0, DistanceUnit.METRIC, bulgarian))
                .isEqualTo("1234 kilometers")
        }
    }

    private inline fun withPhoneLocale(locale: Locale, block: () -> Unit) {
        val before = LocaleList.getDefault()
        try {
            LocaleList.setDefault(LocaleList(locale))
            block()
        } finally {
            LocaleList.setDefault(before)
        }
    }

    @Test
    fun theShippedLanguagesAreTheOnesTheAppDeclares() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }
        val config = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(root, "app/src/main/res/xml/locales_config.xml"))
        val nodes = config.getElementsByTagName("locale")
        val declared = (0 until nodes.length)
            .map { Locale.forLanguageTag((nodes.item(it) as Element).getAttribute("android:name")).language }
            .toSet()
        assertThat(LocaleUnits.SHIPPED_LANGUAGES).containsExactlyElementsIn(declared)
    }
}
