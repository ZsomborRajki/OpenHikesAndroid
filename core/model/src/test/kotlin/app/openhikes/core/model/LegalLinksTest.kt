package app.openhikes.core.model

import app.openhikes.core.model.LegalLinks.PageLanguage
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Element

class LegalLinksTest {
    @Test
    fun everyLocaleTheAppDeclaresOpensItsOwnPages() {
        // Read from locales_config.xml itself, so a language added there without pages on
        // openhikes.app fails here rather than open English pages beside its own strings.
        val declared = declaredLocales()
        assertThat(declared).isNotEmpty()
        declared.forEach(::assertOpensItsOwnPages)
    }

    @Test
    fun swedishOpensItsPagesByItselfOnceTheAppDeclaresIt() {
        // The site publishes Swedish already; the app's Swedish strings come later (#308). Until
        // then a Swedish phone is shown the English strings, so it asks for the English pages.
        // Once locales_config.xml gains `sv`, the test above holds it as this one does, with no
        // change here or in LegalLinks.
        assertOpensItsOwnPages("sv")
        assertThat(LegalLinks.pageLanguage("sv-FI")).isEqualTo(PageLanguage.SWEDISH)
        assertThat(LegalLinks.pageLanguage("en-SE")).isEqualTo(PageLanguage.ENGLISH)
    }

    @Test
    fun everyLanguageTheSitePublishesIsReachable() {
        assertThat(PUBLISHED_PAGES.keys.map(LegalLinks::pageLanguage)).containsExactlyElementsIn(PageLanguage.entries)
    }

    @Test
    fun aRegionalVariantOpensItsLanguagesPages() {
        assertThat(LegalLinks.pageLanguage("de-AT")).isEqualTo(PageLanguage.GERMAN)
        assertThat(LegalLinks.pageLanguage("de-CH")).isEqualTo(PageLanguage.GERMAN)
        assertThat(LegalLinks.pageLanguage("fr-CA")).isEqualTo(PageLanguage.FRENCH)
        assertThat(LegalLinks.pageLanguage("es-419")).isEqualTo(PageLanguage.SPANISH)
        assertThat(LegalLinks.pageLanguage("nl-BE")).isEqualTo(PageLanguage.DUTCH)
        assertThat(LegalLinks.pageLanguage("en-GB")).isEqualTo(PageLanguage.ENGLISH)
        assertThat(LegalLinks.pageLanguage("ja-JP")).isEqualTo(PageLanguage.JAPANESE)
        assertThat(LegalLinks.pageLanguage("de_AT")).isEqualTo(PageLanguage.GERMAN)
    }

    @Test
    fun portugueseOpensPortugalsPagesWhereAndroidReadsPortugalsStrings() {
        assertThat(LegalLinks.pageLanguage("pt-BR")).isEqualTo(PageLanguage.PORTUGUESE_BRAZIL)
        assertThat(LegalLinks.pageLanguage("pt-PT")).isEqualTo(PageLanguage.PORTUGUESE_PORTUGAL)
        // No region is Brazil's Portuguese, as `pt` resolves to `values-pt-rBR`.
        assertThat(LegalLinks.pageLanguage("pt")).isEqualTo(PageLanguage.PORTUGUESE_BRAZIL)
        // CLDR puts these under Portugal's Portuguese, and Android's resources follow it.
        assertThat(LegalLinks.pageLanguage("pt-AO")).isEqualTo(PageLanguage.PORTUGUESE_PORTUGAL)
        assertThat(LegalLinks.pageLanguage("pt-MZ")).isEqualTo(PageLanguage.PORTUGUESE_PORTUGAL)
        assertThat(LegalLinks.pageLanguage("pt-CH")).isEqualTo(PageLanguage.PORTUGUESE_PORTUGAL)
        // A region CLDR gives no parent reads Brazil's, the language's representative variant.
        assertThat(LegalLinks.pageLanguage("pt-US")).isEqualTo(PageLanguage.PORTUGUESE_BRAZIL)
    }

    @Test
    fun aLanguageWithoutPagesOrNoLanguageOpensTheEnglishPages() {
        listOf(null, "", "ko-KR", "sr-Latn-RS", "zh-Hans-CN", "not a tag").forEach { language ->
            assertWithMessage("$language").that(LegalLinks.pageLanguage(language)).isEqualTo(PageLanguage.ENGLISH)
        }
        assertThat(PageLanguage.ENGLISH.privacyPolicyUrl).isEqualTo("https://openhikes.app/privacy/")
        assertThat(PageLanguage.ENGLISH.termsUrl).isEqualTo("https://openhikes.app/terms/")
        assertThat(PageLanguage.ENGLISH.supportUrl).isEqualTo("https://openhikes.app/support/")
    }

    @Test
    fun noPageIsEverTakenForASharedHike() {
        PageLanguage.entries.flatMap { listOf(it.privacyPolicyUrl, it.termsUrl, it.supportUrl) }.forEach { page ->
            assertWithMessage(page).that(SharedHikeLinkId.fromLink(page)).isNull()
        }
    }

    @Test
    fun theProjectStaysOnGitHub() {
        assertThat(LegalLinks.GITHUB_REPOSITORY_URL).isEqualTo("https://github.com/ZsomborRajki/OpenHikesAndroid")
    }

    private fun assertOpensItsOwnPages(locale: String) {
        val folder = PUBLISHED_PAGES[locale]
        assertWithMessage("$locale has no pages on openhikes.app").that(folder).isNotNull()
        val pages = LegalLinks.pageLanguage(locale)
        assertWithMessage(locale).that(pages.privacyPolicyUrl).isEqualTo("https://openhikes.app/${folder}privacy/")
        assertWithMessage(locale).that(pages.termsUrl).isEqualTo("https://openhikes.app/${folder}terms/")
        assertWithMessage(locale).that(pages.supportUrl).isEqualTo("https://openhikes.app/${folder}support/")
    }

    private fun declaredLocales(): List<String> {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }
        val config = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(root, "app/src/main/res/xml/locales_config.xml"))
        val nodes = config.getElementsByTagName("locale")
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("android:name") }
    }

    private companion object {
        /**
         * Every language openhikes.app publishes the documents in, by the tag `locales_config.xml`
         * gives it, and the folder of its pages: English is the site's root.
         */
        val PUBLISHED_PAGES = mapOf(
            "en-US" to "",
            "de" to "de/",
            "fr" to "fr/",
            "es" to "es/",
            "it" to "it/",
            "ru" to "ru/",
            "pl" to "pl/",
            "uk" to "uk/",
            "ro" to "ro/",
            "nl" to "nl/",
            "hr" to "hr/",
            "tr" to "tr/",
            "el" to "el/",
            "hu" to "hu/",
            "cs" to "cs/",
            "pt-BR" to "pt-BR/",
            "pt-PT" to "pt-PT/",
            "sv" to "sv/",
            "ja" to "ja/"
        )
    }
}
