package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientTickEffect
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import kotlinx.coroutines.delay

/**
 * Shared leaf for a recording screen's elapsed-time clock.
 *
 * Interactive mode reads [elapsedSecondsNow] every second while [isRunning] and formats seconds;
 * ambient mode suspends second-level ticking, shows whole minutes that stay meaningful at ambient
 * cadence, and refreshes on [AmbientTickEffect] while running. Returning to interactive re-reads
 * [elapsedSecondsNow] immediately from the anchor without replaying missed ticks.
 *
 * A running walk publishes a fresh [anchorKey] with every accepted fix or phone update; in ambient
 * those are not read until the next ambient tick, so the display keeps ambient cadence. A pause, a
 * resume, a new [sessionKey], or a change of mode reads the clock at once.
 */
@Composable
internal fun RecordingClock(
    sessionKey: Any?,
    anchorKey: Any,
    isRunning: Boolean,
    elapsedSecondsNow: () -> Double,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val ambientModeManager = LocalAmbientModeManager.current
    val ambientMode = ambientModeManager?.currentAmbientMode ?: AmbientMode.Interactive
    val isAmbient = ambientMode is AmbientMode.Ambient
    var tick by remember { mutableIntStateOf(0) }
    if (isAmbient) {
        if (ambientModeManager != null && isRunning) {
            ambientModeManager.AmbientTickEffect { tick += 1 }
        }
    } else if (isRunning) {
        LaunchedEffect(anchorKey) {
            while (true) {
                delay(CLOCK_TICK_MILLIS)
                tick += 1
            }
        }
    }
    val currentElapsedSecondsNow by rememberUpdatedState(elapsedSecondsNow)
    val sampledAnchor = if (isAmbient && isRunning) null else anchorKey
    val elapsedSeconds = remember(sessionKey, sampledAnchor, isRunning, isAmbient, tick) {
        currentElapsedSecondsNow()
    }
    val resources = LocalResources.current
    val label = stringResource(R.string.time_hiking)
    val (reading, spoken) = remember(elapsedSeconds, isAmbient, resources) {
        if (isAmbient) {
            WatchFigureFormatter.minutes(resources, elapsedSeconds) to
                WatchFigureFormatter.spokenMinutes(resources, elapsedSeconds)
        } else {
            WatchFigureFormatter.clock(elapsedSeconds, resources.figureLocale).let { it to it }
        }
    }
    Text(
        text = reading,
        style = if (isAmbient) MaterialTheme.typography.titleLarge else MaterialTheme.typography.numeralSmall,
        textAlign = if (isAmbient) TextAlign.Center else null,
        modifier = modifier
            .testTag(testTag)
            .semantics { contentDescription = "$label $spoken" }
    )
}

private const val CLOCK_TICK_MILLIS = 1_000L
