package app.openhikes.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates Settings screen state and persists user preference changes via [UserSettingsRepository].
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val userSettingsRepository: UserSettingsRepository,
    offlineCountryRepository: OfflineCountryRepository,
    hikeRepository: HikeRepository,
    private val libraryBackupRepository: LibraryBackupRepository,
    appBuildInfo: AppBuildInfo
) : ViewModel() {
    private val errorIdGenerator = AtomicLong(0L)
    private val writeTokenGenerator = AtomicLong(0L)
    private val writeTrackerState = MutableStateFlow(WriteTrackerState())
    private val photoStorageBytesState = MutableStateFlow<Long?>(null)
    private val writeLocks = SettingsPreference.entries.associateWith { Mutex() }
    private val hasHikesState = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            hikeRepository.hikes.collect { hikes ->
                hasHikesState.value = hikes.isNotEmpty()
                photoStorageBytesState.value = hikeRepository.measurePhotoStorageBytes()
            }
        }
    }

    private val libraryBackupState = combine(libraryBackupRepository.state, hasHikesState) { backup, hasHikes ->
        backup to hasHikes
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) {
                emit(UserSettings())
            } else {
                throw exception
            }
        },
        offlineCountryRepository.state.map { it.installedByteCount }.distinctUntilChanged(),
        photoStorageBytesState,
        writeTrackerState.map { it.toSaveError() }.distinctUntilChanged(),
        libraryBackupState
    ) { settings, offlineInstalledBytes, photoStorageBytes, saveError, (libraryBackup, hasHikes) ->
        SettingsUiState(
            settings = settings,
            appVersion = appBuildInfo.displayVersion,
            offlineInstalledBytes = offlineInstalledBytes,
            photoStorageBytes = photoStorageBytes,
            isLoaded = true,
            saveError = saveError,
            libraryBackup = libraryBackup,
            hasHikes = hasHikes
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = SettingsUiState(appVersion = appBuildInfo.displayVersion)
    )

    fun onDistanceUnitChange(unit: DistanceUnit) {
        persistPreference(SettingsPreference.DISTANCE_UNIT) {
            userSettingsRepository.setDistanceUnit(unit)
        }
    }

    fun onAutoPauseChange(enabled: Boolean) {
        persistPreference(SettingsPreference.AUTO_PAUSE) {
            userSettingsRepository.setAutoPauseEnabled(enabled)
        }
    }

    fun onHikeRemindersChange(enabled: Boolean) {
        persistPreference(SettingsPreference.HIKE_REMINDERS) {
            userSettingsRepository.setHikeRemindersEnabled(enabled)
        }
    }

    fun onLiveUpdatesChange(enabled: Boolean) {
        persistPreference(SettingsPreference.LIVE_UPDATES) {
            userSettingsRepository.setLiveUpdatesEnabled(enabled)
        }
    }

    fun onKeepScreenAwakeChange(enabled: Boolean) {
        persistPreference(SettingsPreference.KEEP_SCREEN_AWAKE) {
            userSettingsRepository.setKeepScreenAwake(enabled)
        }
    }

    fun onSavePhotosToLibraryChange(enabled: Boolean) {
        persistPreference(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY) {
            userSettingsRepository.setSavePhotosToLibrary(enabled)
        }
    }

    /** Name the system save dialog suggests for a new library backup. */
    fun backupFileName(): String = libraryBackupRepository.backupFileName()

    fun onBackupDestinationPicked(uriString: String?) {
        uriString?.let(libraryBackupRepository::startBackup)
    }

    fun onRestoreSourcePicked(uriString: String?) {
        uriString?.let(libraryBackupRepository::startRestore)
    }

    fun onDismissLibraryBackupOutcome() {
        libraryBackupRepository.dismissOutcome()
    }

    fun onRetrySave() {
        var retriesToLaunch: List<FailedPreferenceWrite> = emptyList()
        writeTrackerState.update { current ->
            val planned = mutableListOf<FailedPreferenceWrite>()
            var nextLatestTokens = current.latestTokens
            var nextRetryingPreferences = current.retryingPreferences
            for (failed in current.failedWrites.values) {
                if (failed.preference in current.retryingPreferences) continue
                val retryToken = writeTokenGenerator.incrementAndGet()
                nextLatestTokens = nextLatestTokens + (failed.preference to retryToken)
                nextRetryingPreferences = nextRetryingPreferences + failed.preference
                planned += failed.copy(token = retryToken)
            }
            retriesToLaunch = planned
            if (planned.isEmpty()) {
                current
            } else {
                current.copy(
                    latestTokens = nextLatestTokens,
                    retryingPreferences = nextRetryingPreferences
                )
            }
        }
        for (retry in retriesToLaunch) {
            viewModelScope.launch {
                executeWrite(
                    preference = retry.preference,
                    token = retry.token,
                    persist = retry.persist
                )
            }
        }
    }

    fun onDismissSaveError() {
        writeTrackerState.update { current ->
            if (current.failedWrites.isEmpty() && current.retryingPreferences.isEmpty()) {
                current
            } else {
                var nextLatestTokens = current.latestTokens
                for (preference in current.retryingPreferences) {
                    nextLatestTokens = nextLatestTokens + (preference to writeTokenGenerator.incrementAndGet())
                }
                current.copy(
                    latestTokens = nextLatestTokens,
                    failedWrites = emptyMap(),
                    retryingPreferences = emptySet()
                )
            }
        }
    }

    private fun persistPreference(preference: SettingsPreference, persist: suspend () -> Unit) {
        var assignedToken = 0L
        writeTrackerState.update { current ->
            val token = writeTokenGenerator.incrementAndGet()
            assignedToken = token
            current.withoutFailure(
                preference = preference,
                nextErrorId = errorIdGenerator::incrementAndGet,
                nextToken = token
            )
        }
        viewModelScope.launch {
            executeWrite(preference = preference, token = assignedToken, persist = persist)
        }
    }

    /**
     * Writes one preference under that preference's lock, so a retried older value can never land
     * after a newer selection: the newer write waits for the retry to finish, then re-checks its
     * own token and stores the latest value last.
     */
    private suspend fun executeWrite(preference: SettingsPreference, token: Long, persist: suspend () -> Unit) =
        writeLocks.getValue(preference).withLock {
            if (writeTrackerState.value.latestTokens[preference] != token) return@withLock
            try {
                persist()
                writeTrackerState.update { current ->
                    if (current.latestTokens[preference] != token) {
                        current
                    } else {
                        current.withoutFailure(
                            preference = preference,
                            nextErrorId = errorIdGenerator::incrementAndGet
                        )
                    }
                }
            } catch (_: IOException) {
                writeTrackerState.update { current ->
                    if (current.latestTokens[preference] != token) {
                        current
                    } else {
                        val failed = FailedPreferenceWrite(
                            preference = preference,
                            token = token,
                            persist = persist
                        )
                        current.copy(
                            failedWrites = current.failedWrites + (preference to failed),
                            retryingPreferences = current.retryingPreferences - preference,
                            errorId = errorIdGenerator.incrementAndGet()
                        )
                    }
                }
            }
        }

    private data class FailedPreferenceWrite(
        val preference: SettingsPreference,
        val token: Long,
        val persist: suspend () -> Unit
    )

    private data class WriteTrackerState(
        val latestTokens: Map<SettingsPreference, Long> = emptyMap(),
        val failedWrites: Map<SettingsPreference, FailedPreferenceWrite> = emptyMap(),
        val retryingPreferences: Set<SettingsPreference> = emptySet(),
        val errorId: Long = 0L
    ) {
        fun toSaveError(): SettingsSaveError? = if (failedWrites.isEmpty()) {
            null
        } else {
            SettingsSaveError(
                id = errorId,
                failedPreferences = failedWrites.keys.toSet()
            )
        }

        fun withoutFailure(
            preference: SettingsPreference,
            nextErrorId: () -> Long,
            nextToken: Long? = null
        ): WriteTrackerState {
            val nextFailedWrites = failedWrites - preference
            val updatedErrorId = if (nextFailedWrites.size != failedWrites.size && nextFailedWrites.isNotEmpty()) {
                nextErrorId()
            } else {
                errorId
            }
            return copy(
                latestTokens = if (nextToken != null) latestTokens + (preference to nextToken) else latestTokens,
                failedWrites = nextFailedWrites,
                retryingPreferences = retryingPreferences - preference,
                errorId = updatedErrorId
            )
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
