package app.openhikes.core.common.storage

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DirectoryRefetchableCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun measuresTheRegularFilesDirectlyInsideTheDirectory() = runTest {
        val directory = tempFolder.newFolder("elevation_squares")
        File(directory, "N46E010.ohel").writeBytes(ByteArray(1_200))
        File(directory, "N46E011.ohel").writeBytes(ByteArray(800))
        File(directory, "N46E011.ohel.123.tmp").writeBytes(ByteArray(30))
        File(directory, "nested").mkdirs()
        File(directory, "nested/inner.ohel").writeBytes(ByteArray(5_000))

        val cache = DirectoryRefetchableCache(directory)

        assertThat(cache.byteCount()).isEqualTo(2_030L)
    }

    @Test
    fun measuresNothingForADirectoryThatWasNeverCreated() = runTest {
        val cache = DirectoryRefetchableCache(File(tempFolder.root, "routing_graph_squares"))

        assertThat(cache.byteCount()).isEqualTo(0L)
        cache.clear()
        assertThat(File(tempFolder.root, "routing_graph_squares").exists()).isFalse()
    }

    @Test
    fun clearRemovesEveryCachedFileAndKeepsTheDirectory() = runTest {
        val directory = tempFolder.newFolder("place_squares")
        File(directory, "a.ohps").writeBytes(ByteArray(64))
        File(directory, "b.ohps").writeBytes(ByteArray(64))
        val cache = DirectoryRefetchableCache(directory)

        cache.clear()

        assertThat(directory.isDirectory).isTrue()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
        assertThat(cache.byteCount()).isEqualTo(0L)
    }

    @Test
    fun clearNeverReachesOutsideTheDirectory() = runTest {
        val directory = tempFolder.newFolder("trail_cells")
        File(directory, "cell.ohtc").writeBytes(ByteArray(16))
        val nested = File(directory, "nested").apply { mkdirs() }
        val nestedFile = File(nested, "kept.bin").apply { writeBytes(ByteArray(8)) }
        val sibling = tempFolder.newFolder("OfflineCountries")
        val country = File(sibling, "AT-20261117.pmtiles").apply { writeBytes(ByteArray(4_096)) }
        val link = File(directory, "country-link.pmtiles")
        Files.createSymbolicLink(link.toPath(), country.toPath())
        val cache = DirectoryRefetchableCache(directory)

        assertThat(cache.byteCount()).isEqualTo(16L)
        cache.clear()

        assertThat(File(directory, "cell.ohtc").exists()).isFalse()
        assertThat(country.length()).isEqualTo(4_096L)
        assertThat(nestedFile.exists()).isTrue()
        assertThat(Files.isSymbolicLink(link.toPath())).isTrue()
    }
}
