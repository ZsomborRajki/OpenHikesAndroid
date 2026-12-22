package app.openhikes.feature.hikes

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf

/**
 * What a screen reader is given to read out from the live regions on screen: Compose reports each
 * change to the accessibility service, and one whose source is a live region is spoken.
 *
 * Make it before the content is set, so that Compose finds the service on.
 */
internal class LiveRegionReadings(private val composeRule: ComposeContentTestRule) {
    private val service = shadowOf(
        ApplicationProvider.getApplicationContext<android.app.Application>()
            .getSystemService(AccessibilityManager::class.java)
    )
    private var eventsRead = 0

    init {
        service.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        service.setTouchExplorationEnabled(true)
        service.setEnabled(true)
    }

    /** The texts read out since the last call. */
    fun next(): List<String> {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(EVENT_BATCH_MILLIS)
        composeRule.waitForIdle()
        val regions = composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .associateBy { it.id }
        val events = service.sentAccessibilityEvents.drop(eventsRead)
        eventsRead += events.size
        return events
            .filter { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }
            .mapNotNull { regions[shadowOf(it).virtualDescendantId] }
            .map { region -> region.texts().joinToString() }
    }

    private fun SemanticsNode.texts(): List<AnnotatedString> =
        config.getOrElse(SemanticsProperties.Text) { children.flatMap { it.texts() } }

    private companion object {
        /** Longer than the pause Compose leaves between two batches of events. */
        const val EVENT_BATCH_MILLIS = 300L
    }
}
