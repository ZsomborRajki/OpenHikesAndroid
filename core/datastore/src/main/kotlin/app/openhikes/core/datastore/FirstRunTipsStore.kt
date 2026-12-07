package app.openhikes.core.datastore

import androidx.datastore.core.DataStore
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsStorageSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Device-local persistence contract for first-run tips retirement and new-hiker status.
 *
 * Stored separately from user preferences in `noBackupFilesDir` so tip dismissals remain strictly
 * device-local and never leak into cloud backups or device-to-device transfers.
 */
interface FirstRunTipsStore {
    /**
     * Reads the current stored snapshot. Throws [java.io.IOException] if the backing store cannot
     * be opened so callers can disable tips instead of mistaking a read failure for a first launch.
     */
    suspend fun readSnapshot(): FirstRunTipsStorageSnapshot

    /**
     * Permanently adds [tips] to the retired set and returns the persisted snapshot.
     */
    suspend fun retireTips(tips: Set<FirstRunTip>): FirstRunTipsStorageSnapshot

    /**
     * Marks the hiker as a new hiker who started their first hike from the map toolbar, optionally
     * retiring [retireTip] in the same atomic transaction, and returns the persisted snapshot.
     */
    suspend fun markNewHiker(retireTip: FirstRunTip? = null): FirstRunTipsStorageSnapshot
}

/**
 * Proto DataStore-backed implementation of [FirstRunTipsStore].
 */
@Singleton
class ProtoFirstRunTipsStore @Inject constructor(private val dataStore: DataStore<FirstRunTipsPreferences>) :
    FirstRunTipsStore {
    override suspend fun readSnapshot(): FirstRunTipsStorageSnapshot = dataStore.data.first().toSnapshot()

    override suspend fun retireTips(tips: Set<FirstRunTip>): FirstRunTipsStorageSnapshot {
        if (tips.isEmpty()) return readSnapshot()
        val updated = dataStore.updateData { prefs ->
            val merged = prefs.retiredTipIdsList.toMutableSet()
            for (tip in tips) {
                merged.add(tip.stableId)
            }
            val sorted = merged.sorted()
            prefs.copy {
                retiredTipIds.clear()
                retiredTipIds.addAll(sorted)
            }
        }
        return updated.toSnapshot()
    }

    override suspend fun markNewHiker(retireTip: FirstRunTip?): FirstRunTipsStorageSnapshot {
        val updated = dataStore.updateData { prefs ->
            val merged = prefs.retiredTipIdsList.toMutableSet()
            if (retireTip != null) {
                merged.add(retireTip.stableId)
            }
            val sorted = merged.sorted()
            prefs.copy {
                isNewHiker = true
                retiredTipIds.clear()
                retiredTipIds.addAll(sorted)
            }
        }
        return updated.toSnapshot()
    }
}

private fun FirstRunTipsPreferences.toSnapshot(): FirstRunTipsStorageSnapshot = FirstRunTipsStorageSnapshot(
    retiredTipIds = retiredTipIdsList.toSet(),
    isNewHiker = isNewHiker
)
