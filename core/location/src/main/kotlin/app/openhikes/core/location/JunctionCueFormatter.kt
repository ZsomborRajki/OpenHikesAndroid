package app.openhikes.core.location

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.LocaleList
import androidx.annotation.StringRes
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Formats junction warnings and distance measurements in a matched locale using app string
 * resources and ICU wide length formatting.
 */
object JunctionCueFormatter {
    fun warningsEnabledAnnouncement(context: Context, stringLocale: Locale = defaultAppLocale(context)): String =
        localizedContext(context, stringLocale).getString(R.string.junction_warnings_enabled_announcement)

    fun formatSpokenCue(
        context: Context,
        cue: JunctionCue,
        unit: DistanceUnit,
        stringLocale: Locale = defaultAppLocale(context),
        measureLocale: Locale = stringLocale
    ): String {
        val localized = localizedContext(context, stringLocale)
        val distanceText = formatSpokenDistance(cue, unit, measureLocale)
        val resId = sentenceResId(cue.maneuver, hasDistance = distanceText != null)
        return if (distanceText == null) {
            localized.getString(resId)
        } else {
            localized.getString(resId, distanceText)
        }
    }

    fun formatSpokenPrompt(context: Context, prompt: JunctionSpeechPrompt): String {
        val target = JunctionSpeechLocaleSelector.resolveAppTarget(context)
        return when (prompt) {
            JunctionSpeechPrompt.WarningsEnabled -> warningsEnabledAnnouncement(context, target.stringCatalogLocale)
            is JunctionSpeechPrompt.Cue -> formatSpokenCue(
                context = context,
                cue = prompt.cue,
                unit = prompt.distanceUnit,
                stringLocale = target.stringCatalogLocale,
                measureLocale = target.preferredVoiceLocale
            )
        }
    }

    internal fun formatPrompt(
        context: Context,
        prompt: JunctionSpeechPrompt,
        language: ResolvedSpeechLanguage
    ): String = when (prompt) {
        JunctionSpeechPrompt.WarningsEnabled -> warningsEnabledAnnouncement(context, language.stringCatalogLocale)
        is JunctionSpeechPrompt.Cue -> formatSpokenCue(
            context = context,
            cue = prompt.cue,
            unit = prompt.distanceUnit,
            stringLocale = language.stringCatalogLocale,
            measureLocale = language.measureLocale
        )
    }

    fun formatSpokenDistance(cue: JunctionCue, unit: DistanceUnit, locale: Locale): String? {
        val rounded = cue.roundedAheadValue(unit)?.roundToInt() ?: return null
        val measureUnit = if (unit == DistanceUnit.IMPERIAL) MeasureUnit.FOOT else MeasureUnit.METER
        return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)
            .format(Measure(rounded, measureUnit))
    }
}

private fun defaultAppLocale(context: Context): Locale =
    JunctionSpeechLocaleSelector.resolveAppTarget(context).stringCatalogLocale

@SuppressLint("AppBundleLocaleChanges")
private fun localizedContext(context: Context, locale: Locale): Context {
    val config = Configuration(context.resources.configuration).apply {
        setLocales(LocaleList(locale))
    }
    return context.createConfigurationContext(config)
}

@StringRes
private fun sentenceResId(maneuver: JunctionManeuver, hasDistance: Boolean): Int = when (maneuver) {
    JunctionManeuver.KEEP_LEFT -> if (hasDistance) {
        R.string.junction_cue_keep_left_at_fork_in
    } else {
        R.string.junction_cue_keep_left_at_fork
    }
    JunctionManeuver.KEEP_RIGHT -> if (hasDistance) {
        R.string.junction_cue_keep_right_at_fork_in
    } else {
        R.string.junction_cue_keep_right_at_fork
    }
    JunctionManeuver.TURN_LEFT -> if (hasDistance) {
        R.string.junction_cue_turn_left_at_junction_in
    } else {
        R.string.junction_cue_turn_left_at_junction
    }
    JunctionManeuver.TURN_RIGHT -> if (hasDistance) {
        R.string.junction_cue_turn_right_at_junction_in
    } else {
        R.string.junction_cue_turn_right_at_junction
    }
    JunctionManeuver.SHARP_LEFT -> if (hasDistance) {
        R.string.junction_cue_turn_sharp_left_at_junction_in
    } else {
        R.string.junction_cue_turn_sharp_left_at_junction
    }
    JunctionManeuver.SHARP_RIGHT -> if (hasDistance) {
        R.string.junction_cue_turn_sharp_right_at_junction_in
    } else {
        R.string.junction_cue_turn_sharp_right_at_junction
    }
    JunctionManeuver.STRAIGHT -> if (hasDistance) {
        R.string.junction_cue_go_straight_at_junction_in
    } else {
        R.string.junction_cue_go_straight_at_junction
    }
}
