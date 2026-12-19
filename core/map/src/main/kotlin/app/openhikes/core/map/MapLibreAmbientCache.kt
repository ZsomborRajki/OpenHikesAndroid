package app.openhikes.core.map

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.openhikes.core.common.storage.RefetchableCache
import app.openhikes.core.model.MAP_CACHE_BYTE_LIMIT
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.io.files.Path
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.offline.OfflineStorageException
import org.maplibre.compose.offline.offlineStorage
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi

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
 * Hands MapLibre [file] for its ambient cache, at most [MAP_CACHE_BYTE_LIMIT].
 *
 * What MapLibre Native does with it, read in the source of the build maplibre-compose 0.20.0 runs
 * (maplibre-native-ffi 0.202610.0, on MapLibre Native 43e10605). Every request the engine makes
 * goes to the app's [OpenHikesMapResourceProvider] ([MapHttpResources], [KeptRasterTiles]), which
 * answers it as the engine's own loader would have; the cache stores those answers as it stored
 * that loader's:
 *
 * - It stores every tile and resource answered, and when a new one would pass the size it deletes
 *   the least recently drawn ones: by size only, never by age (`OfflineDatabase::putInternal`,
 *   `OfflineDatabase::evict`).
 * - Of an answer it keeps the expiry, `must-revalidate`, and the `ETag` and `Last-Modified`
 *   validators. The app reads them from a response as the engine's loader did
 *   (`http::CacheControl::parse`): the expiry from `Cache-Control: max-age`, else `Expires`.
 *   Nothing else is read, so a `no-store` tile is stored like any other.
 * - It draws a stored tile at once unless it expired and must be revalidated
 *   (`Response::isUsable`). Online, [MapHttpResources] asks again when the tile expires, or at once
 *   when it came with no expiry, revalidating with its validator, as the engine's loader did
 *   (`OnlineFileRequest::activate`). Offline what it may draw stays drawn, however old.
 * - It can only be resized, cleared whole, or marked expired whole ([offlineStorage]): nothing
 *   deletes one provider's tiles or the expired ones.
 *
 * Against each tile host's terms, as read on December 19, 2026:
 *
 * - Stadia Maps: item 5 of section 8 of its terms allows standard client-side caching if "the data
 *   is not retained for longer than the HTTP caching headers, or 7 days in the case that a header is
 *   not returned", which an expired tile kept until size eviction does not meet word for word. Its
 *   offline guide asks a cache to "observe the HTTP cache headers", to "attempt revalidate expired
 *   cache entries whenever possible, but may serve a stale tile if the user's device is offline",
 *   and says "The MapLibre Native offline storage engine in its default configuration is within our
 *   limits": this is that engine at its default size. Whether item 5 reads the same way is an open
 *   question for Stadia, not settled here.
 * - Thunderforest: "Apps may retain tiles beyond the HTTP Expiry date, until fresh tiles are
 *   downloaded." The engine keeps an expired tile until a fresh copy replaces it or size evicts it.
 * - OpenStreetMap: the OSMF tile policy asks clients to "Honour server caching headers
 *   (Cache-Control, Expires, Etag)" and says "Offline use is not permitted on tile.openstreetmap.org."
 *   Its tiles come with `stale-if-error=604800` (a stale tile may stand in for a failed request for 7
 *   days), which this engine does not read, so offline it draws one however old. Not established as
 *   allowed. The cache drops nothing by host or by age, and the app hands it the same expiry and
 *   flag for OpenStreetMap's tiles as the engine's own loader did, so this is unchanged.
 * - OpenFreeMap: its terms limit offline downloads (at most 3,000 tiles and 50 MB each, started by
 *   the user) and say nothing about a client's cache of the tiles a map viewed.
 *
 * The size is set here, not left to the library, because the Stadia tiles this cache can hold count
 * toward the 100 MB a device Stadia allows ([app.openhikes.core.model.KeptTileQuota.STADIA]).
 */
@OptIn(ExperimentalMaplibreComposeApi::class)
internal fun MapRuntimeOptions.Builder.useAmbientCache(file: File) {
    cacheFile = Path(file.absolutePath)
    maximumCacheSizeBytes = MAP_CACHE_BYTE_LIMIT
}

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
