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
        val swedish = Locale.forLanguageTag("sv-SE")
        // Strings fall back to English: figures are English too, with the Swedish region's digits.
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
    fun aSwedishPhoneReadsEnglishFiguresBesideTheAppsEnglishStrings() {
        val swedish = Locale.forLanguageTag("sv-SE")
        val before = Locale.getDefault()
        try {
            Locale.setDefault(swedish)
            assertThat(HikeMetricsFormatter.formatDuration(5400.0, swedish)).isEqualTo("1h 30m")
            // English as the Swedish region writes it: international spelling, Swedish decimal comma.
            assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, swedish))
                .isEqualTo("1 metre")
            assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, swedish)).isEqualTo("5,4 km")
        } finally {
            Locale.setDefault(before)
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
