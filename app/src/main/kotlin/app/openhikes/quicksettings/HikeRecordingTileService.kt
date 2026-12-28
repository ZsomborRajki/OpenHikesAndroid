package app.openhikes.quicksettings

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.openhikes.R
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.QuickSettingsRecordingCoordinator
import app.openhikes.core.location.RecordingController
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.HikeRecordingTilePresentation
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.QuickSettingsToggleOutcome
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android Quick Settings [TileService] letting hikers start or stop a hike recording from the
 * notification shade, delegating all state and safety guards to [QuickSettingsRecordingCoordinator].
 *
 * Requires an unlocked device before starting or ending a recording (no one-tap lock-screen Stop),
 * and routes foreground transitions through an immutable [PendingIntent] targeting the non-exported
 * [QuickSettingsCommandActivity] trampoline.
 */
class HikeRecordingTileService : TileService() {
    private var serviceScope: CoroutineScope? = null
    private var listeningJob: Job? = null
    private var lastAppliedPresentation: HikeRecordingTilePresentation? = null
    private var refreshGeneration = 0L
    internal var lastClickJob: Job? = null
        private set

    private val entryPoint: QuickSettingsTileEntryPoint
        get() = EntryPointAccessors.fromApplication(applicationContext, QuickSettingsTileEntryPoint::class.java)

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + entryPoint.mainDispatcher())
    }

    override fun onDestroy() {
        listeningJob?.cancel()
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    override fun onStartListening() {
        super.onStartListening()
        listeningJob?.cancel()
        listeningJob = serviceScope?.launch {
            refreshTileFromStore()
            entryPoint.recordingController().state.collect {
                refreshTileFromStore()
            }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        // What the hiker tapped is what was drawn now: the tile may redraw while the device waits
        // to be unlocked, and a Stop must never act as the Start drawn after it.
        val presented = lastAppliedPresentation
        if (presented == null) {
            // SystemUI can still show the previous service's tile. A refresh cannot tell us
            // which action was tapped, so redraw without queuing a command behind unlock.
            lastClickJob = serviceScope?.launch { refreshTileFromStore() }
        } else if (isLocked) {
            unlockAndRun { performToggleClick(presented) }
        } else {
            performToggleClick(presented)
        }
    }

    private fun performToggleClick(presented: HikeRecordingTilePresentation) {
        lastClickJob = serviceScope?.launch {
            handleToggleOutcome(
                entryPoint.quickSettingsCoordinator().toggleRecording(
                    presentedControlState = presented.controlState,
                    presentedSessionId = presented.sessionId
                )
            )
        }
    }

    internal suspend fun refreshTileFromStore(store: WidgetSnapshotStore = entryPoint.widgetSnapshotStore()) {
        // A click and the listener can read concurrently. Never redraw from an older read.
        val generation = ++refreshGeneration
        val stored = store.loadRecording()
        if (generation != refreshGeneration) return
        applyPresentation(entryPoint.quickSettingsCoordinator().currentPresentation(stored))
    }

    internal fun applyControlState(controlState: HikeRecordingControlState) {
        applyPresentation(HikeRecordingTilePresentation(controlState))
    }

    internal fun applyPresentation(presentation: HikeRecordingTilePresentation) {
        val controlState = presentation.controlState
        val tile = qsTile ?: return
        when (controlState) {
            HikeRecordingControlState.IDLE -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = getString(R.string.qs_tile_start_hike)
                tile.subtitle = getString(R.string.app_name)
                tile.icon = Icon.createWithResource(this, OpenHikesIcons.Hiking)
                tile.contentDescription = getString(R.string.qs_tile_start_hike)
            }
            HikeRecordingControlState.RECORDING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = getString(R.string.qs_tile_stop_hike)
                tile.subtitle = getString(R.string.qs_tile_subtitle_recording)
                tile.icon = Icon.createWithResource(this, OpenHikesIcons.Stop)
                tile.contentDescription = getString(R.string.qs_tile_stop_recording_description)
            }
            HikeRecordingControlState.PAUSED -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = getString(R.string.qs_tile_stop_hike)
                tile.subtitle = getString(R.string.qs_tile_subtitle_paused)
                tile.icon = Icon.createWithResource(this, OpenHikesIcons.Stop)
                tile.contentDescription = getString(R.string.qs_tile_stop_paused_description)
            }
            HikeRecordingControlState.SAVE_FAILED -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = getString(R.string.qs_tile_retry_save)
                tile.subtitle = getString(R.string.qs_tile_subtitle_save_failed)
                tile.icon = Icon.createWithResource(this, OpenHikesIcons.Warning)
                tile.contentDescription = getString(R.string.qs_tile_retry_save_description)
            }
            HikeRecordingControlState.BUSY -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = getString(R.string.qs_tile_finishing)
                tile.subtitle = getString(R.string.app_name)
                tile.icon = Icon.createWithResource(this, OpenHikesIcons.Hiking)
                tile.contentDescription = getString(R.string.qs_tile_finishing)
            }
        }
        tile.updateTile()
        lastAppliedPresentation = presentation
    }

    internal suspend fun handleToggleOutcome(outcome: QuickSettingsToggleOutcome) {
        when (outcome) {
            is QuickSettingsToggleOutcome.StoppedSaved,
            QuickSettingsToggleOutcome.StoppedEmpty,
            QuickSettingsToggleOutcome.AlreadyStopped,
            QuickSettingsToggleOutcome.BusyFinishing,
            QuickSettingsToggleOutcome.RecordingChanged -> refreshTileFromStore()

            QuickSettingsToggleOutcome.NeedsForegroundStart -> launchCommandFromTile(
                command = QuickSettingsCommand.START_RECORDING,
                requestCode = REQUEST_CODE_START_RECORDING
            )

            QuickSettingsToggleOutcome.NeedsWalkEndConfirmation -> launchCommandFromTile(
                command = QuickSettingsCommand.WALK_END_CONFLICT,
                requestCode = REQUEST_CODE_WALK_CONFLICT
            )

            is QuickSettingsToggleOutcome.NeedsDiscardConfirmation -> launchCommandFromTile(
                command = QuickSettingsCommand.STOP_DISCARD_PROMPT,
                requestCode = REQUEST_CODE_STOP_DISCARD,
                target = LiveUpdateActionTarget.Recording(outcome.sessionId)
            )

            // Not saved, though Stop from the shade saves: the recording screen says why, and that
            // the hike is kept.
            QuickSettingsToggleOutcome.StoppedKept -> {
                refreshTileFromStore()
                launchCommandFromTile(
                    command = QuickSettingsCommand.SHOW_KEPT_RECORDING,
                    requestCode = REQUEST_CODE_SHOW_KEPT_RECORDING
                )
            }

            is QuickSettingsToggleOutcome.NeedsSaveRetry -> {
                refreshTileFromStore()
                launchCommandFromTile(
                    command = QuickSettingsCommand.OPEN_SAVE_RETRY,
                    requestCode = REQUEST_CODE_SAVE_RETRY,
                    target = LiveUpdateActionTarget.Recording(outcome.sessionId)
                )
            }

            // Even when Stop failed before a save could be prepared, show the recorder's failure.
            is QuickSettingsToggleOutcome.Failed,
            QuickSettingsToggleOutcome.NeedsDiscardRetry -> {
                refreshTileFromStore()
                launchCommandFromTile(
                    command = QuickSettingsCommand.OPEN_RECORDING_FAILURE,
                    requestCode = REQUEST_CODE_RECORDING_FAILURE
                )
            }
        }
    }

    internal fun buildCommandPendingIntent(
        command: QuickSettingsCommand,
        requestCode: Int,
        target: LiveUpdateActionTarget.Recording? = null
    ): PendingIntent {
        val intent = QuickSettingsCommandActivity.createIntent(this, command, target).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun launchCommandFromTile(
        command: QuickSettingsCommand,
        requestCode: Int,
        target: LiveUpdateActionTarget.Recording? = null
    ) {
        startActivityAndCollapse(buildCommandPendingIntent(command, requestCode, target))
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface QuickSettingsTileEntryPoint {
        fun quickSettingsCoordinator(): QuickSettingsRecordingCoordinator
        fun widgetSnapshotStore(): WidgetSnapshotStore
        fun recordingController(): RecordingController

        @MainDispatcher
        fun mainDispatcher(): CoroutineDispatcher
    }

    private companion object {
        const val REQUEST_CODE_START_RECORDING = 4101
        const val REQUEST_CODE_WALK_CONFLICT = 4102
        const val REQUEST_CODE_STOP_DISCARD = 4103
        const val REQUEST_CODE_SAVE_RETRY = 4104
        const val REQUEST_CODE_SHOW_KEPT_RECORDING = 4105
        const val REQUEST_CODE_RECORDING_FAILURE = 4106
    }
}
