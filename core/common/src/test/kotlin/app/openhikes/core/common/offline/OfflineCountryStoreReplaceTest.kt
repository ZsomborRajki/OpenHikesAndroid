package app.openhikes.core.common.offline

import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A repair puts a whole file where the index already names a damaged one. That Android allows each
 * step of it only a device shows: `OfflineCountryRepairInstrumentedTest` (`:app`).
 */
class OfflineCountryStoreReplaceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val store by lazy { OfflineCountryStore(File(tempFolder.root, "OfflineCountries")) }
    private val basemap = file(OfflineFileRole.BASEMAP, "AT")
    private val extras = file(OfflineFileRole.EXTRAS, "AT-extras")
    private val kept = InstalledCountryRecord(
        country = OfflineCountry(
            id = "AT",
            build = "20261117",
            schema = 4,
            bounds = OfflineBounds(9.5, 46.4, 17.0, 49.0),
            files = listOf(basemap, extras)
        ),
        installedAtEpochMillis = 1L
    )

    @Before
    fun keepADamagedMap() {
        store.prepare()
        store.fileFor(basemap).writeText(OLD)
        store.fileFor(extras).writeText(OLD)
        store.stagedFileFor(basemap).writeText(NEW)
    }

    @Test
    fun aKeptFileIsReplacedAndNotLeftBehind() {
        store.install(listOf(basemap), keeping = listOf(kept))

        assertThat(store.fileFor(basemap).readText()).isEqualTo(NEW)
        assertThat(mapsOnDisk()).containsExactly(basemap.fileName, extras.fileName)
    }

    @Test
    fun aRefusedReplacementPutsBothFilesBack() {
        assertThrows(IOException::class.java) {
            store.install(listOf(basemap), keeping = listOf(kept)) { throw IOException("Disk full") }
        }

        assertNothingReplaced()
    }

    @Test
    fun aMissingSecondFilePutsTheFirstOneBack() {
        assertThrows(IOException::class.java) { store.install(listOf(basemap, extras), keeping = listOf(kept)) }

        assertNothingReplaced()
    }

    @Test
    fun aStagedFileThatCannotBeMovedLeavesTheKeptOne() {
        try {
            store.stagingDirectory.setWritable(false, false)
            // Root, or a file system without permissions, can still move it: nothing to check.
            assumeFalse(Files.isWritable(store.stagingDirectory.toPath()))

            assertThrows(IOException::class.java) { store.install(listOf(basemap), keeping = listOf(kept)) }
        } finally {
            store.stagingDirectory.setWritable(true, false)
        }
        assertNothingReplaced()
    }

    /** What the process leaves where it dies between the two moves, of the install or of its rollback. */
    @Test
    fun aFileMovedAsideWhenTheProcessDiedIsPutBack() {
        val aside = File(store.directory, ".previous-${basemap.fileName}")
        assertThat(store.fileFor(basemap).renameTo(aside)).isTrue()

        store.restoreReplaced(listOf(kept))
        store.sweep(keeping = listOf(kept), pending = emptyList())

        assertThat(store.fileFor(basemap).readText()).isEqualTo(OLD)
        assertThat(mapsOnDisk()).containsExactly(basemap.fileName, extras.fileName)
    }

    /** What it leaves where it dies after both moves: the new file stays, and the old one is swept. */
    @Test
    fun aFileMovedAsideNeverTakesTheNewOnesPlace() {
        File(store.directory, ".previous-${basemap.fileName}").writeText(OLD)
        store.fileFor(basemap).writeText(NEW)

        store.restoreReplaced(listOf(kept))
        store.sweep(keeping = listOf(kept), pending = emptyList())

        assertThat(store.fileFor(basemap).readText()).isEqualTo(NEW)
        assertThat(mapsOnDisk()).containsExactly(basemap.fileName, extras.fileName)
    }

    private fun assertNothingReplaced() {
        assertThat(store.fileFor(basemap).readText()).isEqualTo(OLD)
        assertThat(store.stagedFileFor(basemap).readText()).isEqualTo(NEW)
        assertThat(mapsOnDisk()).containsExactly(basemap.fileName, extras.fileName)
    }

    private fun mapsOnDisk(): List<String> = store.directory.listFiles().orEmpty().filter { it.isFile }.map { it.name }

    private fun file(role: OfflineFileRole, name: String) = OfflineCountryFile(
        role = role,
        path = "countries/$name-20261117.pmtiles",
        byteCount = 3L,
        sha256 = "",
        minimumZoom = 0,
        maximumZoom = 14
    )

    private companion object {
        const val OLD = "old"
        const val NEW = "new"
    }
}
