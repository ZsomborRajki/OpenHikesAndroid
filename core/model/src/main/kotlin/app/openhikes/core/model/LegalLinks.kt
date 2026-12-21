package app.openhikes.core.model

import java.util.Locale

/**
 * Where the privacy policy, the terms and the support page are, and the project's repository.
 *
 * The three documents are published at openhikes.app from the OpenHikesWeb repository, one page per
 * document for both the Android and the iOS app, in English at the site's root and in every other
 * language in a folder named for it: `https://openhikes.app/privacy/` translates as
 * `https://openhikes.app/de/privacy/`. The app opens the page in the language its own strings are
 * shown in ([pageLanguage]), so a screen that says *Datenschutzerklärung* opens the German policy.
 * `docs/privacy-policy.md` and `docs/terms.md` in this repository are the Android app's record of
 * the two, not the text a hiker is given (see *Documentation ownership* in `AGENTS.md`).
 */
object LegalLinks {
    const val GITHUB_REPOSITORY_URL = "https://github.com/ZsomborRajki/OpenHikesAndroid"
    private const val SITE_URL = "https://openhikes.app"

    /**
     * The languages the site publishes the three documents in. A language the app ships has to have
     * one, and `LegalLinksTest` fails on a locale in `locales_config.xml` that does not. Swedish is
     * published ahead of the app's Swedish strings, so it opens once the app shows them.
     */
    enum class PageLanguage(val tag: String) {
        ENGLISH("en"),
        CZECH("cs"),
        GERMAN("de"),
        GREEK("el"),
        SPANISH("es"),
        FRENCH("fr"),
        CROATIAN("hr"),
        HUNGARIAN("hu"),
        ITALIAN("it"),
        JAPANESE("ja"),
        DUTCH("nl"),
        POLISH("pl"),
        PORTUGUESE_BRAZIL("pt-BR"),
        PORTUGUESE_PORTUGAL("pt-PT"),
        ROMANIAN("ro"),
        RUSSIAN("ru"),
        SWEDISH("sv"),
        TURKISH("tr"),
        UKRAINIAN("uk");

        val privacyPolicyUrl: String get() = page("privacy")
        val termsUrl: String get() = page("terms")
        val supportUrl: String get() = page("support")

        private fun page(document: String): String =
            if (this == ENGLISH) "$SITE_URL/$document/" else "$SITE_URL/$tag/$document/"
    }

    /**
     * The pages for [appLanguage], the BCP 47 tag of the language the app's strings are shown in,
     * not the phone's first language: a phone set to a language the app does not ship shows English
     * strings, and opens English pages.
     *
     * A regional variant reads its language's pages, as Android reads its strings: `de-AT` and
     * `de-CH` open the German ones, `fr-CA` the French ones. Portuguese is the one language with two
     * sets, and its region decides as it decides between `values-pt-rBR` and `values-pt-rPT`:
     * Portugal and the regions whose Portuguese CLDR derives from Portugal's (Angola, Mozambique and
     * the rest of [PORTUGAL_PAGE_REGIONS]) read Portugal's pages; Brazil, any other region, and `pt`
     * with no region, which is Brazil's Portuguese, read Brazil's. Anything else, or nothing, is
     * English, the language at the site's root.
     */
    fun pageLanguage(appLanguage: String?): PageLanguage {
        val locale = Locale.forLanguageTag(appLanguage.orEmpty().replace('_', '-'))
        return when (val language = locale.language) {
            "pt" -> if (locale.country in PORTUGAL_PAGE_REGIONS) {
                PageLanguage.PORTUGUESE_PORTUGAL
            } else {
                PageLanguage.PORTUGUESE_BRAZIL
            }
            else -> PageLanguage.entries.firstOrNull { it.tag == language } ?: PageLanguage.ENGLISH
        }
    }

    /** Portugal, and the regions CLDR's parent locales put under `pt-PT`. */
    private val PORTUGAL_PAGE_REGIONS: Set<String> =
        setOf("PT", "AO", "CH", "CV", "FR", "GQ", "GW", "LU", "MO", "MZ", "ST", "TL")
}
