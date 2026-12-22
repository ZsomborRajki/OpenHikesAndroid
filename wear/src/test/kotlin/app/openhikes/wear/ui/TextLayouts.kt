package app.openhikes.wear.ui

import android.icu.text.BreakIterator
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import java.util.Locale

/** How [text] is laid out on the screen. */
internal fun layoutOf(text: SemanticsNodeInteraction): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    text.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    return layouts.single()
}

/** Whether a line ends where the language disallows a break. */
internal fun splitsAWord(layout: TextLayoutResult, locale: Locale): Boolean {
    val boundaries = BreakIterator.getLineInstance(locale).apply { setText(layout.layoutInput.text.text) }
    return (0 until layout.lineCount - 1).any { line -> !boundaries.isBoundary(layout.getLineEnd(line)) }
}
