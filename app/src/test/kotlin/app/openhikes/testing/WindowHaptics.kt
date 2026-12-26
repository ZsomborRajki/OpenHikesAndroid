package app.openhikes.testing

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import org.robolectric.Shadows.shadowOf

/** The last effect Compose actually asked the Android view hosting this node to perform. */
internal fun SemanticsNodeInteraction.lastWindowHaptic(): Int {
    val host = fetchSemanticsNode().root as ViewRootForTest
    // Compose can share its feedback provider across the window, on an ancestor of the node's view.
    return generateSequence(host.view) { it.parent as? View }
        .map { shadowOf(it).lastHapticFeedbackPerformed() }
        .firstOrNull { it != HapticFeedbackConstants.NO_HAPTICS } ?: HapticFeedbackConstants.NO_HAPTICS
}
