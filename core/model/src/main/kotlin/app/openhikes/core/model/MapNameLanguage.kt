package app.openhikes.core.model

/**
 * The language the map's names are written in: the language the app is showing, as iOS's
 * `VectorTileLabels.appLanguage` has it. A name is read from OpenStreetMap's `name:<language>`
 * first and from the local `name` where the map has no such translation, which for a hamlet is
 * almost always.
 *
 * The app is translated into [APP_LANGUAGES] only, so a phone set to a language the app does not
 * speak shows the app in English and the map's names in English too, or in the local language. The
 * app keeps Brazil's Portuguese and Portugal's apart; OpenStreetMap names either in one `name:pt`.
 */
object MapNameLanguage {
    const val DEFAULT: String = "en"

    /** The languages the app is translated into, as their ISO 639-1 codes. */
    val APP_LANGUAGES: Set<String> = setOf(
        "en", "de", "fr", "es", "it", "ru", "pl", "uk", "ro", "nl", "hr", "tr", "el", "hu", "cs", "pt", "sv", "ja"
    )

    /**
     * The first of [languageTags] (BCP 47, most preferred first, as the app's configuration lists
     * them) the app is translated into, as its language alone, or [DEFAULT].
     */
    fun resolve(languageTags: List<String>): String = languageTags.firstNotNullOfOrNull { tag ->
        canonicalLanguage(tag).takeIf { it in APP_LANGUAGES }
    } ?: DEFAULT

    /** The `name:<language>` property a name in [language] is read from. */
    fun nameKey(language: String): String = "name:$language"

    private fun canonicalLanguage(tag: String): String =
        tag.trim().substringBefore('-').substringBefore('_').lowercase()
}
