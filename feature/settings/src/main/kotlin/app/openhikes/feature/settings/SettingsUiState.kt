package app.openhikes.feature.settings

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.model.UserSettings

/**
 * Identifies an individual user preference persisted from [SettingsCategoryScreen].
 */
enum class SettingsPreference {
    AUTO_PAUSE,
    JUNCTION_WARNINGS,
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
 * [SettingsCategoryRoute] and reported back through `SettingsViewModel.onHealthConnectPromptHandled`.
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
    val showsDisclosure: Boolean = false,
    /**
     * Whether Android lets OpenHikes show all of a hike's notifications, its safety alerts included,
     * asked with the switch off too.
     */
    val notificationsAllowed: Boolean = true
)

/**
 * Android's prompts for *Background Trail Tracking*, launched once by [SettingsCategoryRoute] and reported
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

/** What *Back Up* has to work with. */
enum class LibraryToBackUp {
    /** Not read yet: nothing is said of what it holds. */
    READING,

    /** Read, and it holds no hike. */
    EMPTY,

    HAS_HIKES,

    /**
     * This launch could not open the saved hikes, so there are none to back up and nothing to restore
     * into: that they are missing says nothing about them.
     */
    UNAVAILABLE
}

/**
 * Nothing on the phone opened a file picker for [operation], which therefore never began. A new
 * [occurrence] is another try that failed.
 */
@Immutable
data class BackupPickerFailure(val operation: LibraryBackupOperation, val occurrence: Int)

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
    /** Saved tiles may remain even when none could be counted. */
    val hasUnreadTileClaims: Boolean = false,
    /** The last *Delete All Saved Tiles* left some tiles behind; [keptTileBytes] is what is left. */
    val keptTilesDeleteFailed: Boolean = false,
    val isLoaded: Boolean = false,
    val saveError: SettingsSaveError? = null,
    val retainedLibrary: RetainedLibraryState = RetainedLibraryState(),
    val libraryToBackUp: LibraryToBackUp = LibraryToBackUp.READING,
    val backupPickerFailure: BackupPickerFailure? = null,
    val healthConnect: HealthConnectSetting = HealthConnectSetting(),
    val healthConnectPrompt: HealthConnectPrompt? = null,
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
