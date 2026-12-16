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
    const val WARNINGS_ENABLED_ANNOUNCEMENT = "Junction warnings on"

    fun supportedLocaleTags(): List<String> = JunctionSpeechLocaleSelector.SUPPORTED_LOCALE_TAGS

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

    fun formatFallbackPrompt(prompt: JunctionSpeechPrompt): String = when (prompt) {
        JunctionSpeechPrompt.WarningsEnabled -> WARNINGS_ENABLED_ANNOUNCEMENT
        is JunctionSpeechPrompt.Cue -> {
            val phrase = fallbackManeuverPhrase(prompt.cue.maneuver)
            val rounded = prompt.cue.roundedAheadValue(prompt.distanceUnit)?.roundToInt()
            if (rounded == null) {
                phrase
            } else {
                val unitWord = if (prompt.distanceUnit == DistanceUnit.IMPERIAL) "feet" else "meters"
                "$phrase in $rounded $unitWord"
            }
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

private fun fallbackManeuverPhrase(maneuver: JunctionManeuver): String = when (maneuver) {
    JunctionManeuver.KEEP_LEFT -> "Keep left at the fork"
    JunctionManeuver.KEEP_RIGHT -> "Keep right at the fork"
    JunctionManeuver.TURN_LEFT -> "Turn left at the junction"
    JunctionManeuver.TURN_RIGHT -> "Turn right at the junction"
    JunctionManeuver.SHARP_LEFT -> "Turn sharp left at the junction"
    JunctionManeuver.SHARP_RIGHT -> "Turn sharp right at the junction"
    JunctionManeuver.STRAIGHT -> "Go straight on at the junction"
}
