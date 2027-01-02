package app.openhikes.core.ui.format

import android.icu.text.CaseMap
import app.openhikes.core.model.WordsLocale
import java.util.Locale

/**
 * This text in capitals, as a small caption reads in [locale]. ICU's case mapping, the one
 * Android's own all-caps text uses, follows each language's rules where plain uppercasing does
 * not: Turkish `i` becomes a dotted `İ`, and Greek capitals drop their accents.
 */
fun String.uppercaseForLabel(locale: Locale): String = CaseMap.toUpper().apply(WordsLocale.of(locale), this)
