package app.openhikes.core.map

import app.openhikes.core.model.MAP_CACHE_BYTE_LIMIT
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi

class MapLibreAmbientCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun measuresTheDatabaseWithItsSqliteSidecarsOnly() = runTest {
        val cacheDir = tempFolder.newFolder("cache")
        val database = File(cacheDir, "maplibre-cache.db").apply { writeBytes(ByteArray(40_960)) }
        File(cacheDir, "maplibre-cache.db-wal").writeBytes(ByteArray(8_192))
        File(cacheDir, "maplibre-cache.db-shm").writeBytes(ByteArray(1_024))
        File(cacheDir, "camera_captures").mkdirs()
        File(cacheDir, "camera_captures/capture.jpg").writeBytes(ByteArray(500_000))
        File(cacheDir, "openhikes_tile_preview_http_cache").mkdirs()
        val cache = MapLibreAmbientCache(databaseFile = database, clearAmbientCache = {})

        assertThat(cache.byteCount()).isEqualTo(50_176L)
    }

    @Test
    fun measuresNothingBeforeMapLibreCreatesItsDatabase() = runTest {
        val cache = MapLibreAmbientCache(
            databaseFile = File(tempFolder.root, "maplibre-cache.db"),
            clearAmbientCache = {}
        )

        assertThat(cache.byteCount()).isEqualTo(0L)
    }

    @Test
    fun hasEntriesComesFromTheDatabaseNotItsSize() = runTest {
        val database = tempFolder.newFile("maplibre-cache.db").apply { writeBytes(ByteArray(8_192)) }
        var holdsEntries = false
        val cache =
            MapLibreAmbientCache(databaseFile = database, readHasEntries = { holdsEntries }, clearAmbientCache = {})

        assertThat(cache.hasEntries()).isFalse()
        holdsEntries = true
        assertThat(cache.hasEntries()).isTrue()
        assertThat(
            MapLibreAmbientCache(
                databaseFile = File(tempFolder.root, "absent.db"),
                readHasEntries = { true },
                clearAmbientCache = {}
            ).hasEntries()
        ).isFalse()
    }

    @Test
    fun clearsThroughMapLibreAndNeverDeletesTheOpenDatabase() = runTest {
        val database = tempFolder.newFile("maplibre-cache.db").apply { writeBytes(ByteArray(4_096)) }
        var clears = 0
        val cache = MapLibreAmbientCache(databaseFile = database, clearAmbientCache = { clears += 1 })

        cache.clear()

        assertThat(clears).isEqualTo(1)
        assertThat(database.length()).isEqualTo(4_096L)
    }

    @Test
    fun reportsUnavailableOfflineStorageAsAnIoFailure() = runTest {
        val unavailable = MapLibreAmbientCache(databaseFile = File(tempFolder.root, "maplibre-cache.db")) {
            error("This map runtime has no offline storage")
        }

        val failure = runCatching { unavailable.clear() }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure?.cause).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun letsCancellationThrough() = runTest {
        val cache = MapLibreAmbientCache(databaseFile = File(tempFolder.root, "maplibre-cache.db")) {
            throw CancellationException("Settings closed")
        }

        val failure = runCatching { cache.clear() }.exceptionOrNull()

        assertThat(failure).isInstanceOf(CancellationException::class.java)
        assertThat(failure).isNotInstanceOf(IOException::class.java)
    }

    @OptIn(ExperimentalMaplibreComposeApi::class)
    @Test
    fun mapLibreGetsTheFileSettingsMeasuresAtTheSizeStadiasQuotaCounts() {
        val database = File(tempFolder.root, "maplibre-cache.db")

        val options = MapRuntimeOptions(MapRuntimeOptions.Standard) { useAmbientCache(database) }

        assertThat(options.cacheFile).isEqualTo(Path(database.absolutePath))
        assertThat(options.maximumCacheSizeBytes).isEqualTo(MAP_CACHE_BYTE_LIMIT)
        // MapLibre's own default, so naming the size changes nothing the map did before.
        assertThat(MapRuntimeOptions.Standard.maximumCacheSizeBytes).isEqualTo(MAP_CACHE_BYTE_LIMIT)
    }
}
