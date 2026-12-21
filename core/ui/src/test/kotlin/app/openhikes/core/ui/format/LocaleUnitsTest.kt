package app.openhikes.core.ui.format

import android.os.LocaleList
import app.openhikes.core.model.DistanceUnit
import com.google.common.truth.Truth.assertThat
import java.io.File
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
        val finnish = Locale.forLanguageTag("fi-FI")
        assertThat(LocaleUnits.appLanguage(finnish, LocaleList(finnish))).isEqualTo(Locale.forLanguageTag("en-FI"))
        assertThat(LocaleUnits.appLanguage(finnish, LocaleList(finnish, Locale.GERMANY)))
            .isEqualTo(Locale.forLanguageTag("de-FI"))
        // Portuguese keeps the country its strings were chosen for.
        val korean = Locale.KOREA
        assertThat(LocaleUnits.appLanguage(korean, LocaleList(korean, Locale.forLanguageTag("pt-PT"))))
            .isEqualTo(Locale.forLanguageTag("pt-PT"))
        // A changed phone list is read again.
        assertThat(LocaleUnits.appLanguage(finnish, LocaleList(finnish, Locale.FRANCE)))
            .isEqualTo(Locale.forLanguageTag("fr-FI"))
    }

    @Test
    fun aFinnishPhoneReadsEnglishFiguresBesideTheAppsEnglishStrings() {
        val finnish = Locale.forLanguageTag("fi-FI")
        val before = Locale.getDefault()
        try {
            Locale.setDefault(finnish)
            assertThat(HikeMetricsFormatter.formatDuration(5400.0, finnish)).isEqualTo("1h 30m")
            // English as the Finnish region writes it: international spelling, Finnish decimal comma.
            assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, finnish))
                .isEqualTo("1 metre")
            assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, finnish)).isEqualTo("5,4 km")
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun aSwedishPhoneReadsSwedishFiguresBesideTheSwedishStrings() {
        val swedish = Locale.forLanguageTag("sv-SE")
        assertThat(LocaleUnits.appLanguage(swedish, LocaleList(Locale.US))).isSameInstanceAs(swedish)
        assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, swedish)).isEqualTo("1 meter")
        assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, swedish)).isEqualTo("5,4 km")
        assertThat(HikeMetricsFormatter.formatDuration(5400.0, swedish)).isEqualTo("1\u00A0tim 30\u00A0min")
        assertThat(HikeMetricsFormatter.formatSpokenDuration(5400.0, swedish)).isEqualTo("1 timme 30 minuter")
    }

    @Test
    fun japaneseTakesPrecedenceAndKeepsUnitsAndSpeechInJapanese() {
        val japanese = Locale.JAPAN
        assertThat(LocaleUnits.appLanguage(japanese, LocaleList(japanese, Locale.GERMANY))).isEqualTo(japanese)
        assertThat(HikeMetricsFormatter.formatDistance(5_400.0, DistanceUnit.METRIC, japanese)).isEqualTo("5.4 km")
        assertThat(HikeMetricsFormatter.formatSpokenElevation(120.0, DistanceUnit.METRIC, japanese))
            .isEqualTo("120 メートル")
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
