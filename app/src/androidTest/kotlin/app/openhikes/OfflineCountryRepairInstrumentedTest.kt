package app.openhikes

import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/**
 * Replacing a downloaded map the index still names, as a repair does, in a folder of the app's own.
 *
 * Only a device shows what Android lets an app do with its own files: it refuses a hard link, which
 * the JVM of the unit tests allows.
 */
class OfflineCountryRepairInstrumentedTest {
    private val folder =
        File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "RepairedCountries")
    private val store = OfflineCountryStore(folder)
    private val file = OfflineCountryFile(
        role = OfflineFileRole.BASEMAP,
        path = "countries/AT-20261117.pmtiles",
        byteCount = 8L,
        sha256 = "",
        minimumZoom = 0,
        maximumZoom = 14
    )
    private val kept = InstalledCountryRecord(
        country = OfflineCountry(
            id = "AT",
            build = "20261117",
            schema = 4,
            bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.0, north = 49.0),
            files = listOf(file)
        ),
        installedAtEpochMillis = 1L
    )

    @Before
    fun damageTheKeptMap() {
        folder.deleteRecursively()
        store.prepare()
        store.fileFor(file).writeText("damaged")
        store.stagedFileFor(file).writeText("repaired")
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    @Test
    fun theRepairedMapTakesTheDamagedOnesPlace() {
        store.install(listOf(file), keeping = listOf(kept)) { store.writeInstalled(listOf(kept)) }

        assertThat(store.fileFor(file).readText()).isEqualTo("repaired")
        assertThat(store.stagedFileFor(file).exists()).isFalse()
    }

    @Test
    fun aRepairThatCannotBeListedLeavesBothFilesWhereTheyWere() {
        val diskFull = IOException("Disk full")
        val refusal = assertThrows(IOException::class.java) {
            store.install(listOf(file), keeping = listOf(kept)) { throw diskFull }
        }

        assertThat(refusal).isSameInstanceAs(diskFull)
        assertThat(store.fileFor(file).readText()).isEqualTo("damaged")
        assertThat(store.stagedFileFor(file).readText()).isEqualTo("repaired")
    }
}
