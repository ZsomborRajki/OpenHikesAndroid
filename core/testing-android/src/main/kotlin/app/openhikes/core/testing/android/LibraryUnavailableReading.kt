package app.openhikes.core.testing.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import app.openhikes.core.ui.testing.LibraryStorageTestTags

/**
 * Checks that a hiker can read to the end that the saved hikes could not be opened, in a window too
 * low for the whole sentence: it is not cut off, and scrolling brings its last line up with at least
 * the line before it. Only native graphics measure text as a phone does.
 */
fun ComposeContentTestRule.assertLibraryNoticeScrollsToItsEnd() {
    val sentence = onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE)
    val windowBottom = onRoot().getUnclippedBoundsInRoot().bottom
    val layouts = mutableListOf<TextLayoutResult>()
    sentence.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> read(layouts) }
    val layout = layouts.single()
    check(!layout.hasVisualOverflow) { "The sentence is cut off at ${layout.size}" }
    val start = sentence.getUnclippedBoundsInRoot()
    check(start.bottom > windowBottom) { "The window is not low: it ends at $windowBottom, the sentence is at $start" }

    onNode(hasScrollAction() and hasAnyDescendant(hasTestTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE)))
        .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, PAST_THE_END_PX) }
    waitForIdle()

    sentence.assertIsDisplayed()
    val end = sentence.getUnclippedBoundsInRoot()
    check(end.bottom <= windowBottom) { "The sentence still ends under the window at $windowBottom: $end" }
    val shown = sentence.fetchSemanticsNode().boundsInRoot.height
    check(shown >= layout.getLineBottom(1)) { "Only $shown px of the sentence show at a time" }
}

private const val PAST_THE_END_PX = 100_000f
