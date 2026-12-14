package app.openhikes.core.map

import android.content.Context
import app.openhikes.core.common.storage.RefetchableCache
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.offline.OfflineStorageException
import org.maplibre.compose.offline.offlineStorage

private const val MAPLIBRE_CACHE_FILE_NAME = "maplibre-cache.db"

/** SQLite writes beside its database; all of it is the cache's disk use. */
private val DATABASE_SIDECAR_SUFFIXES = listOf("", "-wal", "-shm", "-journal")

/**
 * The database MapLibre keeps its ambient cache in: the tiles, styles, sprites, and glyphs the
 * map drew, kept so the same area draws again without asking the network.
 *
 * [MapRuntimeConfigurator] hands MapLibre this file, so the file Settings measures is the one
 * MapLibre writes by construction rather than a copy of the library's private default.
 */
internal fun mapLibreCacheFile(context: Context): File = File(context.cacheDir, MAPLIBRE_CACHE_FILE_NAME)

/**
 * MapLibre's ambient tile cache as a [RefetchableCache] for Settings' *Map Cache*.
 *
 * Measured as the database and its SQLite sidecars. Cleared through MapLibre's own offline
 * storage, never by deleting the file under the open database; Settings measures again afterwards,
 * so it reports whatever the file then takes. OpenHikes keeps no MapLibre offline packs
 * (downloaded countries are PMTiles archives of their own), so the ambient cache is everything the
 * database holds.
 */
@Singleton
internal class MapLibreAmbientCache(private val databaseFile: File, private val clearAmbientCache: suspend () -> Unit) :
    RefetchableCache {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        databaseFile = mapLibreCacheFile(context),
        clearAmbientCache = { DefaultMapRuntime.instance.offlineStorage.clearAmbientCache() }
    )

    override suspend fun byteCount(): Long = DATABASE_SIDECAR_SUFFIXES.sumOf { suffix ->
        File(databaseFile.path + suffix).takeIf(File::isFile)?.length() ?: 0L
    }

    override suspend fun clear() {
        val refusal: RuntimeException? = try {
            clearAmbientCache()
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: OfflineStorageException) {
            error
        } catch (error: IllegalStateException) {
            // No offline storage, or a runtime closed or not yet initialized.
            error
        }
        if (refusal != null) throw IOException("MapLibre could not clear its ambient cache", refusal)
    }
}
