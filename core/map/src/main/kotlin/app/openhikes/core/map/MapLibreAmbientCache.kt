package app.openhikes.core.map

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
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
internal class MapLibreAmbientCache(
    private val databaseFile: File,
    private val readHasEntries: (File) -> Boolean = ::mapLibreCacheHasEntries,
    private val clearAmbientCache: suspend () -> Unit
) : RefetchableCache {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        databaseFile = mapLibreCacheFile(context),
        clearAmbientCache = { DefaultMapRuntime.instance.offlineStorage.clearAmbientCache() }
    )

    /**
     * Whether the database still holds a tile or resource. A cleared and packed database keeps its
     * schema's pages, so its size alone would keep Clear offered with nothing left to remove.
     */
    override suspend fun hasEntries(): Boolean = databaseFile.isFile && readHasEntries(databaseFile)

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

/**
 * Reads, without writing, whether MapLibre's cache database holds any tile or resource. SQLite
 * allows a second connection beside MapLibre's own, so this never disturbs the map. When the
 * database cannot be read (MapLibre mid-migration, a corrupt file) it answers `true`: offering a
 * Clear that turns out to do nothing is better than hiding one that would free space.
 *
 * The database is MapLibre's, so its error handler does nothing: the platform's default deletes a
 * database it finds corrupt, and this read must never be able to delete MapLibre's file. It runs
 * once when Settings measures, never while tiles load.
 */
internal fun mapLibreCacheHasEntries(databaseFile: File): Boolean = try {
    SQLiteDatabase.openDatabase(
        databaseFile.path,
        null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        DatabaseErrorHandler { }
    ).use { database ->
        database.rawQuery(HAS_ENTRIES_QUERY, null).use { cursor -> cursor.moveToFirst() && cursor.getInt(0) != 0 }
    }
} catch (_: SQLiteException) {
    true
}

private const val HAS_ENTRIES_QUERY =
    "SELECT EXISTS(SELECT 1 FROM tiles) OR EXISTS(SELECT 1 FROM resources)"
