package app.openhikes.feature.settings

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.UserSettings

/**
 * Identifies an individual user preference persisted from [SettingsScreen].
 */
enum class SettingsPreference {
    DISTANCE_UNIT,
    AUTO_PAUSE,
    HIKE_REMINDERS,
    LIVE_UPDATES,
    KEEP_SCREEN_AWAKE,
    SAVE_PHOTOS_TO_LIBRARY,
    SAVES_HIKES_TO_HEALTH_CONNECT,
    COMMONS_PHOTOS,
    AUTO_SAVE_TILES,
    BACKGROUND_TRAIL_TRACKING
}

/**
 * Recoverable settings persistence failure shown in [SettingsScreen] until retried, superseded,
 * or dismissed.
 */
@Immutable
data class SettingsSaveError(val id: Long, val failedPreferences: Set<SettingsPreference> = emptySet())

/**
 * What Health Connect allows right now, read when Settings opens and each time it comes back to
 * the front, since the hiker can change it in Health Connect at any time.
 */
@Immutable
data class HealthConnectSetting(
    val isLoaded: Boolean = false,
    val availability: HealthConnectAvailability = HealthConnectAvailability.AVAILABLE,
    val canWriteSessions: Boolean = false,
    val wasDenied: Boolean = false
)

/**
 * A step the route takes outside the app for *Save Hikes to Health Connect*, consumed once by
 * [SettingsRoute] and reported back through `SettingsViewModel.onHealthConnectPromptHandled`.
 */
@Immutable
data class HealthConnectPrompt(val id: Long, val kind: Kind) {
    enum class Kind {
        /** Health Connect's own screen asking for OpenHikes's write permissions. */
        REQUEST_PERMISSION,

        /** The store page that updates an outdated Health Connect. */
        UPDATE_PROVIDER
    }
}

/**
 * *Background Trail Tracking* as Settings shows it: what stops it running, or which trail it
 * watches for, and whether the explanation Android's location prompts must follow is open.
 */
@Immutable
data class BackgroundTrackingSetting(
    val status: BackgroundTrailTrackingStatus = BackgroundTrailTrackingStatus.OFF,
    val watchedTrailTitle: String? = null,
    val showsDisclosure: Boolean = false
)

/**
 * Android's prompts for *Background Trail Tracking*, launched once by [SettingsRoute] and reported
 * back through `SettingsViewModel.onBackgroundLocationPromptHandled`. The route asks for each one
 * OpenHikes does not hold yet, in this order: location while in use (Android grants all the time
 * only on top of it), notifications (a walk started with the app closed must be seen), then
 * location all the time, which Android answers by opening its settings.
 */
@Immutable
data class BackgroundLocationPrompt(val id: Long)

/**
 * Whether Auto-Pause may read the phone's step counter, checked when Settings opens and each time
 * it comes back to the front, since the hiker can change it in system settings at any time.
 * [isSupported] is false on a phone without a step counter, where Settings shows no row for it.
 */
@Immutable
data class MotionSensorsSetting(val isSupported: Boolean = false, val isGranted: Boolean = false)

/**
 * Immutable UI state rendered by [SettingsScreen].
 */
@Immutable
data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val appVersion: String = "",
    val offlineInstalledBytes: Long = 0L,
    val photoStorageBytes: Long? = null,
    /** What every re-fetchable cache takes; `null` until measured and while a clear is under way. */
    val mapCacheBytes: Long? = null,
    /** Whether any cache holds something a clear would remove; disk use alone can't tell. */
    val canClearMapCache: Boolean = false,
    /**
     * What the tiles *Auto-Save Tiles* kept around the hikes take; `null` until measured and while
     * they are being deleted.
     */
    val keptTileBytes: Long? = null,
    /** The last *Delete All Saved Tiles* left some tiles behind; [keptTileBytes] is what is left. */
    val keptTilesDeleteFailed: Boolean = false,
    /**
     * The allowances for kept tiles that had no room for part of the map around some hikes and have
     * none now, among those whose maps the hiker can use; empty while the tiles are being deleted.
     */
    val fullKeptTileQuotas: Set<KeptTileQuota> = emptySet(),
    val isLoaded: Boolean = false,
    val saveError: SettingsSaveError? = null,
    val libraryBackup: LibraryBackupState = LibraryBackupState.Idle,
    val hasHikes: Boolean = false,
    val healthConnect: HealthConnectSetting = HealthConnectSetting(),
    val healthConnectPrompt: HealthConnectPrompt? = null,
    /** Google Play says this account holds OpenHikes Pro; until it says so, the row opens the paywall. */
    val isProSubscribed: Boolean = false,
    val motionSensors: MotionSensorsSetting = MotionSensorsSetting(),
    val backgroundTracking: BackgroundTrackingSetting = BackgroundTrackingSetting(),
    val backgroundLocationPrompt: BackgroundLocationPrompt? = null
) {
    /**
     * The switch reads as on only while hikes would actually be saved: the hiker turned it on and
     * Health Connect still lets OpenHikes write sessions.
     */
    val savesHikesToHealthConnect: Boolean
        get() = settings.savesHikesToHealthConnect &&
            healthConnect.availability == HealthConnectAvailability.AVAILABLE &&
            healthConnect.canWriteSessions
}
