package app.openhikes.core.datastore

import androidx.datastore.core.DataStore
import app.openhikes.core.common.watch.WatchTrailStampStore
import javax.inject.Inject

/** In the phone's excluded preferences, outside every manual backup and the library itself. */
class ProtoWatchTrailStampStore @Inject constructor(private val preferences: DataStore<UserPreferences>) :
    WatchTrailStampStore {
    override suspend fun update(next: (Long) -> Long): Long = preferences.updateData { prefs ->
        prefs.copy { watchTrailLastStampMillis = next(prefs.watchTrailLastStampMillis) }
    }.watchTrailLastStampMillis
}
