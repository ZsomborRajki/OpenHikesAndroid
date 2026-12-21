package app.openhikes.core.ui.format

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
