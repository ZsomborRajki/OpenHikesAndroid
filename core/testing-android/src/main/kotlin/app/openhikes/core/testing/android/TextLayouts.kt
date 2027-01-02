package app.openhikes.core.testing.android

import android.icu.text.BreakIterator
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult

/** How the text is laid out on the screen. Only native graphics measure it as a phone does. */
fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    return layouts.single()
}

/** Checks that the whole text is there and that no line of it ends inside a word. */
fun SemanticsNodeInteraction.assertWordsAreWhole(): SemanticsNodeInteraction {
    val layout = textLayout()
    val text = layout.layoutInput.text.text
    // Not hasVisualOverflow: a layout read back from a short text is as wide as it could have been.
    val widest = (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }
    check(!layout.didOverflowHeight && widest <= layout.size.width + 1) { "“$text” is cut off at ${layout.size}" }
    val breaks = BreakIterator.getLineInstance()
    breaks.setText(text)
    for (line in 0 until layout.lineCount - 1) {
        val end = layout.getLineEnd(line)
        check(breaks.isBoundary(end)) { "“$text” is broken inside a word, after “${text.take(end)}”" }
    }
    return this
}
