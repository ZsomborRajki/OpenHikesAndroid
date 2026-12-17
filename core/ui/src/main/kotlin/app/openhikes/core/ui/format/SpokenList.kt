package app.openhikes.core.ui.format

import java.util.Locale

/**
 * These items as one spoken list, joined the way [locale] joins them: `A and B`, `A, B, and C` in
 * English, `A, B und C` in German.
 */
fun spokenList(items: List<String>, locale: Locale = Locale.getDefault()): String =
    LocaleUnits.of(locale).andList.format(items)
