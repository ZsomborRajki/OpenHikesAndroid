package app.openhikes.wear.ui

import androidx.compose.runtime.Immutable
import app.openhikes.core.common.watch.WatchWalkVersion

/**
 * What the watch's recording screen asks for: each is the `WatchRecorder` call of its name, but for
 * [onOpenLocationSettings], which opens the watch's settings.
 */
@Immutable
data class WatchRecordingActions(
    val onStart: () -> Unit = {},
    val onPause: () -> Unit = {},
    val onResume: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onContinue: () -> Unit = {},
    val onSaveInterrupted: () -> Unit = {},
    val onRetrySave: () -> Unit = {},
    val onRetryRead: () -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onAcknowledge: () -> Unit = {},
    val onRetryRejected: () -> Unit = {},
    val onDiscardRejected: (walkId: String, version: WatchWalkVersion) -> Unit = { _, _ -> },
    val onOpenLocationSettings: () -> Unit = {}
)
