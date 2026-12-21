package app.openhikes.core.ui.format

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.LegalLinks.PageLanguage
import app.openhikes.core.ui.R
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppLanguageTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun everyTranslationNamesItsOwnLocale() {
        declaredLocales().forEach { tag ->
            val locale = Locale.forLanguageTag(tag)
            RuntimeEnvironment.setQualifiers(
                if (locale.country.isEmpty()) locale.language else "${locale.language}-r${locale.country}"
            )
            assertWithMessage(tag).that(context.getString(R.string.app_language_tag)).isEqualTo(tag)
        }
    }

    @Test
    @Config(qualifiers = "de-rAT")
    fun anAustrianPhoneOpensTheGermanPagesBesideTheGermanStrings() {
        assertThat(context.legalPages()).isEqualTo(PageLanguage.GERMAN)
    }

    @Test
    fun aPhoneInALanguageTheAppDoesNotShipOpensTheEnglishPagesBesideTheEnglishStrings() {
        // Klingon: neither the app nor the site will ever ship it.
        val configuration = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList(Locale.forLanguageTag("tlh")))
        }
        val klingon = context.createConfigurationContext(configuration)
        assertThat(klingon.getString(R.string.app_language_tag)).isEqualTo("en-US")
        assertThat(klingon.legalPages()).isEqualTo(PageLanguage.ENGLISH)
    }

    @Test
    @Config(qualifiers = "sv-rSE")
    fun aSwedishPhoneOpensThePagesOfTheLanguageItsStringsAreShownIn() {
        // The site publishes Swedish pages ahead of the app's Swedish strings (#308): until they
        // ship a Swedish phone reads English strings and opens English pages, and from then on it
        // reads Swedish ones and opens Swedish pages, with no change here.
        val pages = when (val tag = context.getString(R.string.app_language_tag)) {
            "en-US" -> PageLanguage.ENGLISH
            "sv" -> PageLanguage.SWEDISH
            else -> error("A Swedish phone read the strings of $tag")
        }
        assertThat(context.legalPages()).isEqualTo(pages)
    }

    @Test
    @Config(qualifiers = "pt")
    fun portugueseWithNoCountryReadsBrazilsStringsAndPages() {
        assertThat(context.legalPages()).isEqualTo(PageLanguage.PORTUGUESE_BRAZIL)
    }

    @Test
    @Config(qualifiers = "pt-rAO")
    fun angolanPortugueseReadsPortugalsStringsAndPages() {
        assertThat(context.legalPages()).isEqualTo(PageLanguage.PORTUGUESE_PORTUGAL)
    }

    @Test
    fun aLanguageListOpensThePagesOfTheLanguageItsStringsFellTo() {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList(Locale.forLanguageTag("tlh"), Locale.forLanguageTag("hu-HU")))
        }
        assertThat(context.createConfigurationContext(configuration).legalPages()).isEqualTo(PageLanguage.HUNGARIAN)
    }

    @Test
    fun japaneseTakesPrecedenceOverGermanForStringsAndLegalPages() {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList(Locale.JAPAN, Locale.GERMANY))
        }
        val japanese = context.createConfigurationContext(configuration)
        assertThat(japanese.getString(R.string.app_language_tag)).isEqualTo("ja")
        assertThat(japanese.legalPages()).isEqualTo(PageLanguage.JAPANESE)
    }

    private fun declaredLocales(): List<String> {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }
        val config = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(root, "app/src/main/res/xml/locales_config.xml"))
        val nodes = config.getElementsByTagName("locale")
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("android:name") }
    }
}
