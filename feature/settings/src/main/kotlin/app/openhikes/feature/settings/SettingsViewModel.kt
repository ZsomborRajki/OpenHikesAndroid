package app.openhikes.feature.settings

import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.data.DriveSync
import app.openhikes.core.data.HealthConnectGateway
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.data.MapCacheRepository
import app.openhikes.core.data.MapCacheUsage
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.BackgroundTrailTracking
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.KeptTileUsage
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.navigation.SettingsCategory
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates Settings screen state, persists user preference changes via [UserSettingsRepository],
 * measures and clears the map cache via [MapCacheRepository], and measures and deletes the tiles
 * *Auto-Save Tiles* kept via [KeptTileStore].
 */
@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions")
class SettingsViewModel @Inject constructor(
    private val userSettingsRepository: UserSettingsRepository,
    offlineCountryRepository: OfflineCountryRepository,
    hikeRepository: HikeRepository,
    private val libraryBackupRepository: LibraryBackupRepository,
    internal val driveSync: DriveSync,
    private val mapCacheRepository: MapCacheRepository,
    appBuildInfo: AppBuildInfo,
    private val healthConnectGateway: HealthConnectGateway,
    private val keptTileStore: KeptTileStore,
    private val motionSensorAccess: MotionSensorAccess,
    private val backgroundTrailTracking: BackgroundTrailTracking,
    private val trailWalkController: TrailWalkController,
    libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    private val errorIdGenerator = AtomicLong(0L)
    private val writeTokenGenerator = AtomicLong(0L)
    private val writeTrackerState = MutableStateFlow(WriteTrackerState())
    private val photoStorageBytesState = MutableStateFlow<Long?>(null)
    private val writeLocks = SettingsPreference.entries.associateWith { Mutex() }
    private val libraryToBackUpState = MutableStateFlow(LibraryToBackUp.READING)
    private val backupPickerFailureState = MutableStateFlow<BackupPickerFailure?>(null)
    private val healthConnectState = MutableStateFlow(HealthConnectSetting())
    private val healthConnectPromptState = MutableStateFlow<HealthConnectPrompt?>(null)
    private val backgroundDisclosureState = MutableStateFlow(false)
    private val backgroundLocationPromptState = MutableStateFlow<BackgroundLocationPrompt?>(null)

    /** Health Connect's own permission screen, launched by [SettingsCategoryRoute] for a permission prompt. */
    val healthConnectPermissionContract: ActivityResultContract<Unit, Boolean>
        get() = healthConnectGateway.permissionRequestContract
    private val mapCacheState = MutableStateFlow<MapCacheUsage?>(null)
    private val deletingKeptTilesState = MutableStateFlow(false)
    private val keptTilesDeleteFailedState = MutableStateFlow(false)

    // Only Storage and Backup need the library. Share their one observation and replay just the
    // answer Backup needs. Every edit, even one that leaves a nonempty library, can change its size.
    private val libraryChanges = hikeRepository.hikes
        .map { it.isNotEmpty() }
        .shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

    private val backupAvailability = viewModelScope.launch(start = CoroutineStart.LAZY) {
        launch { libraryBackupRepository.refreshRetainedLibrary() }
        combine(libraryChanges, libraryStorage.unavailability()) { hasHikes, isUnavailable ->
            when {
                isUnavailable -> LibraryToBackUp.UNAVAILABLE
                hasHikes -> LibraryToBackUp.HAS_HIKES
                else -> LibraryToBackUp.EMPTY
            }
        }.collect { libraryToBackUpState.value = it }
    }

    private val storageMeasurements = viewModelScope.launch(start = CoroutineStart.LAZY) {
        launch { mapCacheState.value = mapCacheRepository.measure() }
        launch { keptTileStore.load() }
        libraryChanges.collect { photoStorageBytesState.value = hikeRepository.measurePhotoStorageBytes() }
    }

    /**
     * Changes with every hike a backup or restore gets through, so it is no part of [uiState]:
     * only what shows it runs again.
     */
    val libraryBackup: StateFlow<LibraryBackupState> = libraryBackupRepository.state

    private val keptTileUsage = combine(keptTileStore.usage, deletingKeptTilesState) { usage, deleting ->
        usage.takeIf { it.isMeasured && !deleting }
    }

    private val measuredStorage = combine(
        photoStorageBytesState,
        mapCacheState,
        keptTileUsage,
        keptTilesDeleteFailedState,
        ::MeasuredStorage
    )

    private val backgroundTrackingState = combine(
        backgroundTrailTracking.arming,
        backgroundDisclosureState
    ) { arming, showsDisclosure ->
        BackgroundTrackingSetting(
            status = arming.status,
            watchedTrailTitle = arming.armed?.title,
            showsDisclosure = showsDisclosure,
            notificationsAllowed = arming.allowances.run { notifications && safetyAlerts }
        )
    }

    private val extras = combine(
        healthConnectState,
        healthConnectPromptState,
        motionSensorAccess.isGranted.map { granted -> MotionSensorsSetting(motionSensorAccess.isSupported, granted) },
        backgroundTrackingState,
        backgroundLocationPromptState,
        ::SettingsExtras
    )

    private val backupPage = combine(
        libraryToBackUpState,
        libraryBackupRepository.retainedLibrary,
        backupPickerFailureState,
        ::BackupPage
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) {
                emit(UserSettings())
            } else {
                throw exception
            }
        },
        offlineCountryRepository.state.map { it.installedByteCount }.distinctUntilChanged(),
        measuredStorage,
        writeTrackerState.map { it.toSaveError() }.distinctUntilChanged(),
        combine(backupPage, extras, ::Pair)
    ) {
            settings,
            offlineInstalledBytes,
            storage,
            saveError,
            (backupPage, extras)
        ->
        SettingsUiState(
            settings = settings,
            appVersion = appBuildInfo.displayVersion,
            offlineInstalledBytes = offlineInstalledBytes,
            photoStorageBytes = storage.photoBytes,
            mapCacheBytes = storage.mapCache?.bytes,
            canClearMapCache = storage.mapCache?.hasClearableEntries == true,
            keptTileBytes = storage.keptTileUsage?.totalBytes,
            hasUnreadTileClaims = storage.keptTileUsage?.hasUnreadClaims == true,
            keptTilesDeleteFailed = storage.keptTilesDeleteFailed,
            isLoaded = true,
            saveError = saveError,
            retainedLibrary = backupPage.retainedLibrary,
            libraryToBackUp = backupPage.libraryToBackUp,
            backupPickerFailure = backupPage.pickerFailure,
            healthConnect = extras.healthConnect,
            healthConnectPrompt = extras.healthConnectPrompt,
            motionSensors = extras.motionSensors,
            backgroundTracking = extras.backgroundTracking,
            backgroundLocationPrompt = extras.backgroundLocationPrompt
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = SettingsUiState(appVersion = appBuildInfo.displayVersion)
    )

    fun onAutoPauseChange(enabled: Boolean) {
        persistPreference(SettingsPreference.AUTO_PAUSE) {
            userSettingsRepository.setAutoPauseEnabled(enabled)
        }
    }

    /**
     * Stored by the walk, as the chip on a followed trail is: a walk under way goes by what it stored
     * itself over any read of the settings, so a write past it would change nothing until the next launch.
     */
    fun onJunctionWarningsChange(enabled: Boolean) {
        persistPreference(SettingsPreference.JUNCTION_WARNINGS) {
            if (!trailWalkController.setJunctionWarningsEnabled(enabled)) {
                throw IOException("Junction warnings could not be saved")
            }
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

    fun onAutoSaveTilesChange(enabled: Boolean) {
        persistPreference(SettingsPreference.AUTO_SAVE_TILES) {
            userSettingsRepository.setAutoSaveTilesEnabled(enabled)
        }
    }

    fun onSavePhotosToLibraryChange(enabled: Boolean) {
        persistPreference(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY) {
            userSettingsRepository.setSavePhotosToLibrary(enabled)
        }
    }

    private var requestedDrive = false

    fun onConnectDrive() {
        requestedDrive = true
        driveSync.connect()
    }

    override fun onCleared() {
        if (requestedDrive) driveSync.answerConsent(null)
    }

    /** Name the system save dialog suggests for a new library backup. */
    fun backupFileName(): String = libraryBackupRepository.backupFileName()

    /** [uriString] is null when the picker was closed with nothing picked, which still opened. */
    fun onBackupDestinationPicked(uriString: String?) {
        backupPickerFailureState.value = null
        uriString?.let(libraryBackupRepository::startBackup)
    }

    fun onCommonsPhotosChange(enabled: Boolean) {
        persistPreference(SettingsPreference.COMMONS_PHOTOS) {
            userSettingsRepository.setCommonsPhotosEnabled(enabled)
        }
    }

    /** [uriString] is null when the picker was closed with nothing picked, which still opened. */
    fun onRestoreSourcePicked(uriString: String?) {
        backupPickerFailureState.value = null
        uriString?.let(libraryBackupRepository::startRestore)
    }

    /** Nothing on the phone opened a file picker for [operation], so it does not begin. */
    fun onBackupPickerUnavailable(operation: LibraryBackupOperation) {
        backupPickerFailureState.update { BackupPickerFailure(operation, occurrence = (it?.occurrence ?: 0) + 1) }
    }

    fun onDeleteRetainedLibrary() {
        libraryBackupRepository.deleteRetainedLibrary()
    }

    /**
     * Dismisses what the Backup page says. A picker that did not open is said in place of an earlier
     * outcome, which nobody has dismissed yet: that is shown again.
     */
    fun onDismissLibraryBackupOutcome() {
        if (backupPickerFailureState.getAndUpdate { null } == null) libraryBackupRepository.dismissOutcome()
    }

    /**
     * Turning the switch on asks Health Connect for permission only now, when the hiker asked for
     * it, and only when OpenHikes does not have it yet. Turning it off writes nothing more and
     * leaves the sessions already saved where they are.
     */
    fun onSavesHikesToHealthConnectChange(enabled: Boolean) {
        if (!enabled) {
            healthConnectState.update { it.copy(wasDenied = false) }
            persistPreference(SettingsPreference.SAVES_HIKES_TO_HEALTH_CONNECT) {
                userSettingsRepository.setSavesHikesToHealthConnect(false)
            }
            return
        }
        val availability = healthConnectGateway.availability()
        healthConnectState.update { it.copy(availability = availability) }
        when (availability) {
            HealthConnectAvailability.UNAVAILABLE -> Unit
            HealthConnectAvailability.NEEDS_UPDATE -> prompt(HealthConnectPrompt.Kind.UPDATE_PROVIDER)
            HealthConnectAvailability.AVAILABLE -> viewModelScope.launch {
                val canWrite = canWriteSessions()
                healthConnectState.update { it.copy(canWriteSessions = canWrite) }
                if (canWrite) {
                    persistPreference(SettingsPreference.SAVES_HIKES_TO_HEALTH_CONNECT) {
                        userSettingsRepository.setSavesHikesToHealthConnect(true)
                    }
                } else {
                    prompt(HealthConnectPrompt.Kind.REQUEST_PERMISSION)
                }
            }
        }
    }

    fun onHealthConnectPermissionResult(canWriteSessions: Boolean) {
        healthConnectState.update {
            it.copy(isLoaded = true, canWriteSessions = canWriteSessions, wasDenied = !canWriteSessions)
        }
        if (canWriteSessions) {
            persistPreference(SettingsPreference.SAVES_HIKES_TO_HEALTH_CONNECT) {
                userSettingsRepository.setSavesHikesToHealthConnect(true)
            }
        }
    }

    fun onHealthConnectPromptHandled(promptId: Long) {
        healthConnectPromptState.update { current -> current?.takeUnless { it.id == promptId } }
    }

    /**
     * *Background Trail Tracking* is off until the hiker turns it on here. Turning it on with
     * location already allowed all the time just turns it on, asking for notifications first when
     * they are off: a walk started with the app closed has to be seen. Without location all the
     * time it first explains what that is for, as Google Play requires before Android's own
     * prompt, and asks nothing until the hiker continues. Turning it off forgets the armed trail
     * at once.
     */
    fun onBackgroundTrailTrackingChange(enabled: Boolean) {
        val arming = backgroundTrailTracking.arming.value
        if (enabled && arming.access != BackgroundLocationAccess.ALL_THE_TIME) {
            backgroundDisclosureState.value = true
            return
        }
        backgroundDisclosureState.value = false
        persistBackgroundTrailTracking(enabled)
        if (enabled && !arming.allowances.notifications) {
            backgroundLocationPromptState.value = BackgroundLocationPrompt(id = errorIdGenerator.incrementAndGet())
        }
    }

    /**
     * The hiker read the explanation and continued: the switch goes on, and stays on whatever
     * Android's prompts come to, its row then saying what is missing and offering Android's settings.
     */
    fun onBackgroundTrackingDisclosureContinue() {
        if (!backgroundDisclosureState.value) return
        backgroundDisclosureState.value = false
        persistBackgroundTrailTracking(true)
        backgroundLocationPromptState.value = BackgroundLocationPrompt(id = errorIdGenerator.incrementAndGet())
    }

    /** Not now: nothing was asked and nothing changes. */
    fun onBackgroundTrackingDisclosureDismiss() {
        backgroundDisclosureState.value = false
    }

    fun onBackgroundLocationPromptHandled(promptId: Long) {
        backgroundLocationPromptState.update { current -> current?.takeUnless { it.id == promptId } }
    }

    /** Android's location prompt or settings page closed: read what it now allows. */
    fun onBackgroundLocationResult() {
        backgroundTrailTracking.refreshAccess()
    }

    /**
     * Only the open category checks its permissions. Start each library observer once per
     * Settings visit, so returning from a file picker or Offline Maps keeps its work.
     */
    fun onResume(category: SettingsCategory) {
        when (category) {
            SettingsCategory.HIKING -> motionSensorAccess.refresh()
            SettingsCategory.NOTIFICATIONS -> backgroundTrailTracking.refreshAccess()
            SettingsCategory.HEALTH_PHOTOS -> refreshHealthConnect()
            SettingsCategory.STORAGE -> storageMeasurements.start()
            SettingsCategory.BACKUP -> backupAvailability.start()
            SettingsCategory.ABOUT -> Unit
        }
    }

    private fun persistBackgroundTrailTracking(enabled: Boolean) {
        persistPreference(SettingsPreference.BACKGROUND_TRAIL_TRACKING) {
            userSettingsRepository.setBackgroundTrailTrackingEnabled(enabled)
        }
    }

    /**
     * The hiker chose Continue on the Motion Sensors explanation: they agreed to the uses it names,
     * and the row is about to ask with the system prompt where access is missing, so the recording
     * screen never asks again on its own.
     */
    fun onMotionAccessAsked() {
        viewModelScope.launch {
            runCatching { userSettingsRepository.setMotionDisclosureAccepted(MotionSensorsDisclosure.CURRENT_VERSION) }
            runCatching { userSettingsRepository.setMotionAccessAsked(true) }
        }
    }

    fun onMotionAccessAnswered() {
        motionSensorAccess.refresh()
    }

    /**
     * Empties every re-fetchable cache, then shows what is left, measured again. The figure reads
     * as measuring meanwhile, which also keeps the button from starting a second clear.
     */
    fun onClearMapCache() {
        val cache = mapCacheState.value ?: return
        if (!cache.hasClearableEntries) return
        mapCacheState.value = null
        viewModelScope.launch {
            mapCacheState.value = mapCacheRepository.clear()
        }
    }

    /**
     * *Delete All Saved Tiles*: every hike's kept tiles, and the map cache with them, as on iPhone,
     * so nothing of a map viewed stays behind. Both figures read as measuring until it is done,
     * which also keeps a second delete from starting. A delete that left tiles behind says so, and
     * the amount then shows what is left.
     */
    fun onDeleteAllKeptTiles() {
        if (deletingKeptTilesState.value) return
        deletingKeptTilesState.value = true
        keptTilesDeleteFailedState.value = false
        mapCacheState.value = null
        viewModelScope.launch {
            try {
                keptTilesDeleteFailedState.value = keptTileStore.clear().isFailure
                mapCacheState.value = mapCacheRepository.clear()
            } finally {
                deletingKeptTilesState.value = false
            }
        }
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

    private fun refreshHealthConnect() {
        viewModelScope.launch {
            val availability = healthConnectGateway.availability()
            val canWrite = availability == HealthConnectAvailability.AVAILABLE && canWriteSessions()
            healthConnectState.update {
                it.copy(isLoaded = true, availability = availability, canWriteSessions = canWrite)
            }
        }
    }

    private suspend fun canWriteSessions(): Boolean =
        healthConnectGateway.grantedWriteTypes().getOrNull()?.contains(HealthConnectDataType.EXERCISE) == true

    private fun prompt(kind: HealthConnectPrompt.Kind) {
        healthConnectPromptState.value = HealthConnectPrompt(id = errorIdGenerator.incrementAndGet(), kind = kind)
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

    private data class MeasuredStorage(
        val photoBytes: Long?,
        val mapCache: MapCacheUsage?,
        val keptTileUsage: KeptTileUsage?,
        val keptTilesDeleteFailed: Boolean
    )

    private data class BackupPage(
        val libraryToBackUp: LibraryToBackUp,
        val retainedLibrary: RetainedLibraryState,
        val pickerFailure: BackupPickerFailure?
    )

    private data class SettingsExtras(
        val healthConnect: HealthConnectSetting,
        val healthConnectPrompt: HealthConnectPrompt?,
        val motionSensors: MotionSensorsSetting,
        val backgroundTracking: BackgroundTrackingSetting,
        val backgroundLocationPrompt: BackgroundLocationPrompt?
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
