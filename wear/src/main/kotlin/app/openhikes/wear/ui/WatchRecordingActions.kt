package app.openhikes.wear.ui

import androidx.compose.runtime.Immutable

/** What the watch's recording screen asks for: each is the `WatchRecorder` call of its name. */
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
    val onDiscardRejected: (walkId: String) -> Unit = {}
)
