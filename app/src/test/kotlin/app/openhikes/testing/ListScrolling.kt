package app.openhikes.testing

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performSemanticsAction

/** Further than any journey's list runs, so one scroll by it ends at the list's end. */
private const val PAST_THE_END_PX = 100_000f

/** Scrolls a scrollable list as far down as it goes, as a hiker flinging it to its end would. */
internal fun SemanticsNodeInteraction.scrollToEnd() {
    performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, PAST_THE_END_PX) }
}

/** Whether a scrollable list shows its end: nothing more below to scroll to. */
internal fun SemanticsNodeInteraction.isAtEnd(): Boolean {
    val range = fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
    return range.value() >= range.maxValue()
}
