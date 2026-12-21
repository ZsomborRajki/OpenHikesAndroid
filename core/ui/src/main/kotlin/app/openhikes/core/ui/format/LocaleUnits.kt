package app.openhikes.core.ui.format

import android.icu.number.LocalizedNumberFormatter
import android.icu.number.NumberFormatter
import android.icu.number.NumberFormatter.UnitWidth
import android.icu.number.Precision
import android.icu.text.ListFormatter
import android.icu.text.MeasureFormat
import android.icu.util.MeasureUnit
import android.os.LocaleList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * ICU's own words for units in one [locale]: the symbols, the spelled-out names TalkBack reads with
 * the plural form the number needs, and the way a language strings two units together. ICU ships
 * these for every language Android runs in, so the formatters take them from here rather than from
 * string resources, and need no `Context`.
 *
 * Every formatter here is ICU's immutable, thread-safe kind, built the first time a locale asks for
 * it and kept: the recording clock, GPS fixes and the widget format on every tick, and a tick only
 * formats a number. A change of language arrives as a new [Locale], which gets its own entry.
 *
 * The words are in the language the app's own strings are in ([of] resolves it), falling back
 * with the strings when the phone uses a language the app does not ship.
 */
internal class LocaleUnits private constructor(locale: Locale) {
    private val base: LocalizedNumberFormatter = NumberFormatter.withLocale(locale)

    val integer: LocalizedNumberFormatter = base.precision(Precision.integer())
    val percent: LocalizedNumberFormatter = integer.unit(MeasureUnit.PERCENT)

    val kilometersShort = Fixed(MeasureUnit.KILOMETER, UnitWidth.SHORT)
    val kilometersWide = Fixed(MeasureUnit.KILOMETER, UnitWidth.FULL_NAME)
    val metersShort = Fixed(MeasureUnit.METER, UnitWidth.SHORT)
    val metersWide = Fixed(MeasureUnit.METER, UnitWidth.FULL_NAME)
    val milesShort = Fixed(MeasureUnit.MILE, UnitWidth.SHORT)
    val milesWide = Fixed(MeasureUnit.MILE, UnitWidth.FULL_NAME)
    val feetShort = Fixed(MeasureUnit.FOOT, UnitWidth.SHORT)
    val feetWide = Fixed(MeasureUnit.FOOT, UnitWidth.FULL_NAME)
    val kilometersPerHourShort = Fixed(MeasureUnit.KILOMETER_PER_HOUR, UnitWidth.SHORT)
    val kilometersPerHourWide = Fixed(MeasureUnit.KILOMETER_PER_HOUR, UnitWidth.FULL_NAME)
    val milesPerHourShort = Fixed(MeasureUnit.MILE_PER_HOUR, UnitWidth.SHORT)
    val milesPerHourWide = Fixed(MeasureUnit.MILE_PER_HOUR, UnitWidth.FULL_NAME)

    val celsiusWide: LocalizedNumberFormatter = integer.unit(MeasureUnit.CELSIUS).unitWidth(UnitWidth.FULL_NAME)
    val fahrenheitWide: LocalizedNumberFormatter =
        integer.unit(MeasureUnit.FAHRENHEIT).unitWidth(UnitWidth.FULL_NAME)

    val hectopascals = UpTo(MeasureUnit.HECTOPASCAL)
    val inchesOfMercury = UpTo(MeasureUnit.INCH_HG)
    val kilometersUpTo = UpTo(MeasureUnit.KILOMETER)
    val milesUpTo = UpTo(MeasureUnit.MILE)
    val millimetersPerHour = UpTo(MeasureUnit.MILLIMETER, MeasureUnit.HOUR)
    val inchesPerHour = UpTo(MeasureUnit.INCH, MeasureUnit.HOUR)

    /**
     * `1h`, `30m`, `45s`: the compact clock of the stats and notifications. ICU's narrowest units,
     * except where they stop being words: Ukrainian narrow minutes are a bare `х`, and Turkish
     * narrow hours are `s`, the letter its seconds start with (`2s 5d`). Swedish narrow minutes
     * use `m`, also the symbol for meters. These languages take ICU's short units:
     * `1 год 30 хв`, `2 sa. 5 dk.`, and `1 tim 30 min`.
     *
     * A figure keeps its unit on its line: a stat at 200% font wraps `10 Std. 30 Min.` between the
     * hours and the minutes, never between `30` and `Min.`.
     */
    val compactDuration = DurationUnits(
        if (locale.language in SHORT_COMPACT_CLOCK_LANGUAGES) UnitWidth.SHORT else UnitWidth.NARROW,
        keepFigureWithUnit = true
    )

    /** `2 hr`, `40 min`: daylight left. */
    val shortDuration = DurationUnits(UnitWidth.SHORT)

    /** `1 hour`, `30 minutes`: what TalkBack reads. */
    val wideDuration = DurationUnits(UnitWidth.FULL_NAME)

    /** Two units side by side as the language says them: `1 hour 30 minutes`, `1 Stunde, 30 Minuten`. */
    val narrowUnitList: ListFormatter =
        ListFormatter.getInstance(locale, ListFormatter.Type.UNITS, ListFormatter.Width.NARROW)

    /** Two units as the language writes them out in full: `2 hours, 10 minutes`. */
    val wideUnitList: ListFormatter =
        ListFormatter.getInstance(locale, ListFormatter.Type.UNITS, ListFormatter.Width.WIDE)

    /** A spoken list ending in the language’s “and”: `fog, ice, and snow`. */
    val andList: ListFormatter =
        ListFormatter.getInstance(locale, ListFormatter.Type.AND, ListFormatter.Width.WIDE)

    /**
     * The unit as it stands beside a figure: `km`, `mi`, `км`. Cut from a formatted figure, since
     * [MeasureFormat.getUnitDisplayName] gives a unit's name, which is `miles` in English.
     */
    val kilometerSymbol: String = symbolOf(kilometersShort)
    val mileSymbol: String = symbolOf(milesShort)

    private fun symbolOf(unit: Fixed): String {
        val figure = integer.format(SYMBOL_SAMPLE.toLong()).toString()
        val whole = unit.format(SYMBOL_SAMPLE, 0)
        return whole.replaceFirst(figure, "").trim(' ', '\u00A0', '\u202F')
    }

    /** A unit shown with exactly 0 or 1 decimal: `750 m`, `5.4 km`, `2.0 mi`. */
    inner class Fixed(unit: MeasureUnit, width: UnitWidth) {
        private val withUnit = base.unit(unit).unitWidth(width)
        private val whole = withUnit.precision(Precision.integer())
        private val tenths = withUnit.precision(Precision.fixedFraction(1))

        fun format(value: Double, fractionDigits: Int): String =
            (if (fractionDigits == 0) whole else tenths).format(value).toString()
    }

    /** A unit shown with as many decimals as it has, up to two: `10 km`, `6.2 mi`, `29.92 inHg`. */
    inner class UpTo(unit: MeasureUnit, perUnit: MeasureUnit? = null) {
        private val withUnit = base.unit(unit).unitWidth(UnitWidth.SHORT)
            .let { if (perUnit != null) it.perUnit(perUnit) else it }
        private val byDigits = Array(MAX_FRACTION_DIGITS + 1) { withUnit.precision(Precision.maxFraction(it)) }

        fun format(value: Double, maxFractionDigits: Int): String =
            byDigits[maxFractionDigits.coerceIn(0, MAX_FRACTION_DIGITS)].format(value).toString()
    }

    /** Whole days, hours, minutes and seconds at one width, each with the plural its number takes. */
    inner class DurationUnits(width: UnitWidth, private val keepFigureWithUnit: Boolean = false) {
        private val counted = integer.unitWidth(width)
        private val days = counted.unit(MeasureUnit.DAY)
        private val hours = counted.unit(MeasureUnit.HOUR)
        private val minutes = counted.unit(MeasureUnit.MINUTE)
        private val seconds = counted.unit(MeasureUnit.SECOND)

        fun days(count: Long): String = text(days, count)
        fun hours(count: Long): String = text(hours, count)
        fun minutes(count: Long): String = text(minutes, count)
        fun seconds(count: Long): String = text(seconds, count)

        private fun text(unit: LocalizedNumberFormatter, count: Long): String {
            val text = unit.format(count).toString()
            return if (keepFigureWithUnit) text.replace(' ', '\u00A0') else text
        }
    }

    companion object {
        private const val MAX_FRACTION_DIGITS = 2
        private const val SYMBOL_SAMPLE = 5.0

        /** Far more than a hiker switches between in one run; past it the cache starts again. */
        private const val MAX_CACHED_LOCALES = 16

        /**
         * The languages the app's strings ship in, as `app/src/main/res/xml/locales_config.xml`
         * declares them (`LocaleUnitsTest` holds the two together).
         */
        internal val SHIPPED_LANGUAGES = setOf(
            "en", "de", "fr", "es", "it", "ru", "pl", "uk", "ro", "nl", "hr", "tr", "el", "hu", "cs", "pt", "sv", "ja"
        )

        private val SHORT_COMPACT_CLOCK_LANGUAGES = setOf("uk", "tr", "sv")

        private val byLocale = ConcurrentHashMap<Locale, LocaleUnits>()
        private val resolved = ConcurrentHashMap<Locale, Resolution>()

        fun of(locale: Locale): LocaleUnits {
            val language = appLanguage(locale)
            return byLocale[language] ?: run {
                if (byLocale.size >= MAX_CACHED_LOCALES) byLocale.clear()
                byLocale.computeIfAbsent(language, ::LocaleUnits)
            }
        }

        /** The language the app's strings are in when [requested] is asked for, on this phone. */
        internal fun appLanguage(requested: Locale): Locale =
            if (requested.language in SHIPPED_LANGUAGES) requested else appLanguage(requested, LocaleList.getDefault())

        /**
         * [requested] where the app ships its language. Otherwise the app's strings fall back down
         * the phone's language list ([preferred]) to the first language they have, or to English,
         * and the figures follow them, keeping [requested]'s region for the digits around them.
         */
        internal fun appLanguage(requested: Locale, preferred: LocaleList): Locale = when {
            requested.language in SHIPPED_LANGUAGES -> requested
            else -> resolved[requested]?.takeIf { it.preferred == preferred }?.locale
                ?: fallBack(requested, preferred).also { locale ->
                    if (resolved.size >= MAX_CACHED_LOCALES) resolved.clear()
                    resolved[requested] = Resolution(preferred, locale)
                }
        }

        private fun fallBack(requested: Locale, preferred: LocaleList): Locale {
            val fallback = (0 until preferred.size()).map { preferred[it] }
                .firstOrNull { it.language in SHIPPED_LANGUAGES }
            val language = fallback?.language ?: "en"
            // Portuguese differs by country, so it keeps the country its strings were chosen for.
            val region = if (language == "pt") fallback?.country.orEmpty() else requested.country
            return runCatching { Locale.Builder().setLanguage(language).setRegion(region).build() }
                .getOrElse { Locale.forLanguageTag(language) }
        }

        private class Resolution(val preferred: LocaleList, val locale: Locale)
    }
}
