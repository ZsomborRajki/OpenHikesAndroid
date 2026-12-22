package app.openhikes.core.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

/**
 * Has TalkBack read this message out, politely, as it appears, and again in the same words each time
 * [occurrence] changes, as when the same action fails a second time. Nothing else that happens on
 * the screen repeats it. The message stays the node it was, so TalkBack’s focus on it is kept.
 *
 * It goes on the message alone, not on its buttons, and the message stands outside any lazy list: a
 * list has no node for what is scrolled away, and one put in above what it shows is.
 */
fun Modifier.announced(occurrence: Int = 0): Modifier = semantics {
    liveRegion = LiveRegionMode.Polite
    // Compose reports any property that changes, this one too, and TalkBack reads out a live region
    // that is reported.
    this[AnnouncedOccurrence] = occurrence
}

private val AnnouncedOccurrence = SemanticsPropertyKey<Int>("AnnouncedOccurrence")
