package app.openhikes.core.ui.format

import android.icu.number.LocalizedNumberFormatter
import android.icu.number.NumberFormatter
import android.icu.number.NumberFormatter.UnitWidth
import android.icu.number.Precision
import android.icu.text.ListFormatter
import android.icu.text.MeasureFormat
import android.icu.util.MeasureUnit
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

    /** `1h`, `30m`, `45s`: the compact clock of the stats and notifications. */
    val narrowDuration = DurationUnits(UnitWidth.NARROW)

    /** `2 hr`, `40 min`: daylight left. */
    val shortDuration = DurationUnits(UnitWidth.SHORT)

    /** `1 hour`, `30 minutes`: what TalkBack reads. */
    val wideDuration = DurationUnits(UnitWidth.FULL_NAME)

    /** Two units side by side as the language writes them in a compact reading: `1h 30m`. */
    val narrowUnitList: ListFormatter =
        ListFormatter.getInstance(locale, ListFormatter.Type.UNITS, ListFormatter.Width.NARROW)

    /** Two units as the language writes them out in full: `2 hours, 10 minutes`. */
    val wideUnitList: ListFormatter =
        ListFormatter.getInstance(locale, ListFormatter.Type.UNITS, ListFormatter.Width.WIDE)

    /** A spoken list ending in the language’s “and”: `fog, ice, and snow`. */
    val andList: ListFormatter =
        ListFormatter.getInstance(locale, ListFormatter.Type.AND, ListFormatter.Width.WIDE)

    private val symbols = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT)
    val kilometerSymbol: String = symbols.getUnitDisplayName(MeasureUnit.KILOMETER)
    val mileSymbol: String = symbols.getUnitDisplayName(MeasureUnit.MILE)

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
    inner class DurationUnits(width: UnitWidth) {
        private val counted = integer.unitWidth(width)
        private val days = counted.unit(MeasureUnit.DAY)
        private val hours = counted.unit(MeasureUnit.HOUR)
        private val minutes = counted.unit(MeasureUnit.MINUTE)
        private val seconds = counted.unit(MeasureUnit.SECOND)

        fun days(count: Long): String = days.format(count).toString()
        fun hours(count: Long): String = hours.format(count).toString()
        fun minutes(count: Long): String = minutes.format(count).toString()
        fun seconds(count: Long): String = seconds.format(count).toString()
    }

    companion object {
        private const val MAX_FRACTION_DIGITS = 2
        private val byLocale = ConcurrentHashMap<Locale, LocaleUnits>()

        fun of(locale: Locale): LocaleUnits = byLocale[locale] ?: byLocale.computeIfAbsent(locale, ::LocaleUnits)
    }
}
