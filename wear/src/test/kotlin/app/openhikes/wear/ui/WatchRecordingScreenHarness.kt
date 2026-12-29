package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.AnnotatedString
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import java.time.ZoneOffset
import org.junit.Rule

/** The same watch screen and recorded actions for recording and transfer questions. */
open class WatchRecordingScreenHarness {
    @get:Rule
    val composeRule = createComposeRule()

    protected val calls = mutableListOf<String>()
    protected var screenState by mutableStateOf<WatchRecordingState>(WatchRecordingState.Idle())
    protected var waiting by mutableStateOf(WaitingWalks(isLoaded = true))
    protected var needsPermission by mutableStateOf(false)
    private val actions = WatchRecordingActions(
        onStart = { calls += "start" },
        onPause = { calls += "pause" },
        onResume = { calls += "resume" },
        onStop = { calls += "stop" },
        onContinue = { calls += "continue" },
        onSaveInterrupted = { calls += "save" },
        onRetrySave = { calls += "retrySave" },
        onRetryRead = { calls += "retryRead" },
        onDiscard = { calls += "discard" },
        onAcknowledge = { calls += "acknowledge" },
        onRetryRejected = { calls += "retryRejected" },
        onDiscardRejected = { id, version -> calls += "discardRejected:$id:${version.digest}" },
        onOpenLocationSettings = { calls += "locationSettings" }
    )
    protected var isLocationOff by mutableStateOf(false)

    protected fun show(initial: WatchRecordingState, restoration: StateRestorationTester? = null) {
        screenState = initial
        val screen: @Composable () -> Unit = {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold {
                    WatchRecordingScreen(
                        isLocationOff = isLocationOff,
                        distanceUnit = DistanceUnit.METRIC,
                        state = screenState,
                        waiting = waiting,
                        needsPermission = needsPermission,
                        actions = actions,
                        nowEpochMillis = { WatchRecordingFixtures.START_MILLIS },
                        zone = ZoneOffset.UTC
                    )
                }
            }
        }
        if (restoration == null) composeRule.setContent(screen) else restoration.setContent(screen)
    }

    protected fun scrollTo(matcher: SemanticsMatcher) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
    }

    protected fun hasTextEqualTo(text: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(text)))
}
