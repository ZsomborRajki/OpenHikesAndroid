package app.openhikes.feature.settings

import androidx.compose.runtime.Immutable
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
    SAVE_PHOTOS_TO_LIBRARY
}

/**
 * Recoverable settings persistence failure shown in [SettingsScreen] until retried, superseded,
 * or dismissed.
 */
@Immutable
data class SettingsSaveError(val id: Long, val failedPreferences: Set<SettingsPreference> = emptySet())

/**
 * Immutable UI state rendered by [SettingsScreen].
 */
@Immutable
data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val appVersion: String = "",
    val offlineInstalledBytes: Long = 0L,
    val photoStorageBytes: Long? = null,
    val isLoaded: Boolean = false,
    val saveError: SettingsSaveError? = null,
    val libraryBackup: LibraryBackupState = LibraryBackupState.Idle,
    val hasHikes: Boolean = false
)
