package app.openhikes.core.model

import java.util.Locale

/**
 * The one rule for which language the app's words are in, for whatever stands among them but comes
 * from the platform: dates, weekdays, months, unit names, lists, and country names.
 */
object WordsLocale {
    /**
     * Android has already matched [locale] to the packaged translations. If it is still a language
     * outside [MapNameLanguage.APP_LANGUAGES], the strings on screen are the default English ones,
     * so this is English too, in the same region to keep its spelling and its order of a date. For a
     * region English has no order for it is the American one, so name the month in such a date.
     */
    fun of(locale: Locale): Locale = if (locale.language in MapNameLanguage.APP_LANGUAGES) {
        locale
    } else {
        runCatching { Locale.Builder().setLocale(Locale.ENGLISH).setRegion(locale.country).build() }
            .getOrDefault(Locale.ENGLISH)
    }
}
