package app.openhikes.feature.settings

import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

/**
 * Delegating [UserSettingsRepository] test double that lets tests suspend individual preference
 * writes and inject per-preference [IOException] failures deterministically.
 */
internal class ControllableUserSettingsRepository(
    private val delegate: FakeUserSettingsRepository = FakeUserSettingsRepository()
) : UserSettingsRepository by delegate {
    private val writeGates = mutableMapOf<SettingsPreference, ArrayDeque<CompletableDeferred<IOException?>>>()
    private val nextFailures = mutableMapOf<SettingsPreference, ArrayDeque<IOException>>()
    private val recordedCalls = mutableListOf<SettingsPreference>()

    val currentSettings: UserSettings
        get() = delegate.currentSettings

    val writeHistory: List<SettingsPreference>
        get() = recordedCalls.toList()

    fun enqueueFailure(preference: SettingsPreference, failure: IOException = IOException("Disk full")) {
        nextFailures.getOrPut(preference) { ArrayDeque() }.addLast(failure)
    }

    fun enqueueGate(preference: SettingsPreference): CompletableDeferred<IOException?> {
        val gate = CompletableDeferred<IOException?>()
        writeGates.getOrPut(preference) { ArrayDeque() }.addLast(gate)
        return gate
    }

    override suspend fun setDistanceUnit(unit: DistanceUnit) {
        runControlledWrite(SettingsPreference.DISTANCE_UNIT) { delegate.setDistanceUnit(unit) }
    }

    override suspend fun setAutoPauseEnabled(enabled: Boolean) {
        runControlledWrite(SettingsPreference.AUTO_PAUSE) { delegate.setAutoPauseEnabled(enabled) }
    }

    override suspend fun setHikeRemindersEnabled(enabled: Boolean) {
        runControlledWrite(SettingsPreference.HIKE_REMINDERS) { delegate.setHikeRemindersEnabled(enabled) }
    }

    override suspend fun setLiveUpdatesEnabled(enabled: Boolean) {
        runControlledWrite(SettingsPreference.LIVE_UPDATES) { delegate.setLiveUpdatesEnabled(enabled) }
    }

    override suspend fun setKeepScreenAwake(enabled: Boolean) {
        runControlledWrite(SettingsPreference.KEEP_SCREEN_AWAKE) { delegate.setKeepScreenAwake(enabled) }
    }

    override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) {
        runControlledWrite(SettingsPreference.AUTO_SAVE_TILES) { delegate.setAutoSaveTilesEnabled(enabled) }
    }

    override suspend fun setSavePhotosToLibrary(enabled: Boolean) {
        runControlledWrite(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY) { delegate.setSavePhotosToLibrary(enabled) }
    }

    private suspend fun runControlledWrite(preference: SettingsPreference, persist: suspend () -> Unit) {
        recordedCalls += preference
        val gate = writeGates[preference]?.removeFirstOrNull()
        if (gate != null) {
            val gatedFailure = gate.await()
            if (gatedFailure != null) throw gatedFailure
        }
        val queuedFailure = nextFailures[preference]?.removeFirstOrNull()
        if (queuedFailure != null) throw queuedFailure
        persist()
    }
}
