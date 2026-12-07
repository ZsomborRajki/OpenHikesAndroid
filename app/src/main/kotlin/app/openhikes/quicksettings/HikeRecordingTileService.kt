package app.openhikes.quicksettings

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.openhikes.MainActivity
import app.openhikes.R
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.QuickSettingsRecordingCoordinator
import app.openhikes.core.location.RecordingController
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.widget.EXTRA_QS_WALK_CONFLICT
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import app.openhikes.widget.buildWidgetLaunchIntent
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
 * Android Quick Settings [TileService] letting hikers start or stop a hike recording directly from
 * the notification shade, delegating all state and safety guards to [QuickSettingsRecordingCoordinator].
 */
class HikeRecordingTileService : TileService() {
    private var serviceScope: CoroutineScope? = null
    private var listeningJob: Job? = null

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
                val stored = entryPoint.widgetSnapshotStore().loadRecording()
                applyControlState(entryPoint.quickSettingsCoordinator().currentControlState(stored))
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
        serviceScope?.launch {
            handleToggleOutcome(entryPoint.quickSettingsCoordinator().toggleRecording())
        }
    }

    internal suspend fun refreshTileFromStore() {
        val stored = entryPoint.widgetSnapshotStore().loadRecording()
        applyControlState(entryPoint.quickSettingsCoordinator().currentControlState(stored))
    }

    internal fun applyControlState(controlState: HikeRecordingControlState) {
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
            HikeRecordingControlState.BUSY -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = getString(R.string.qs_tile_finishing)
                tile.subtitle = getString(R.string.app_name)
                tile.icon = Icon.createWithResource(this, OpenHikesIcons.Hiking)
                tile.contentDescription = getString(R.string.qs_tile_finishing)
            }
        }
        tile.updateTile()
    }

    internal suspend fun handleToggleOutcome(outcome: QuickSettingsToggleOutcome) {
        when (outcome) {
            QuickSettingsToggleOutcome.Started,
            is QuickSettingsToggleOutcome.StoppedSaved,
            QuickSettingsToggleOutcome.StoppedEmpty,
            QuickSettingsToggleOutcome.BusyFinishing,
            is QuickSettingsToggleOutcome.Failed -> refreshTileFromStore()

            QuickSettingsToggleOutcome.NeedsForegroundPermission -> {
                launchActivityFromTile(
                    buildWidgetLaunchIntent(this, TrailWidgetDeepLink.Destination.StartRecording),
                    REQUEST_CODE_START_RECORDING
                )
            }

            is QuickSettingsToggleOutcome.NeedsWalkEndConfirmation -> {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                    putExtra(EXTRA_QS_WALK_CONFLICT, true)
                }
                launchActivityFromTile(intent, REQUEST_CODE_WALK_CONFLICT)
            }

            QuickSettingsToggleOutcome.NeedsDiscardConfirmation -> {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                    putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.stopRecordingUri())
                }
                launchActivityFromTile(intent, REQUEST_CODE_STOP_DISCARD)
            }
        }
    }

    private fun launchActivityFromTile(intent: Intent, requestCode: Int) {
        val pendingIntent = PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        startActivityAndCollapse(pendingIntent)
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
    }
}
