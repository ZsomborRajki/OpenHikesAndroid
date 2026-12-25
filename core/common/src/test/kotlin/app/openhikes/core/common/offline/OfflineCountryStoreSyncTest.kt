package app.openhikes.core.common.offline

import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.io.SyncFailedException
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the store asks the disk to keep, and when. That the disk then keeps it through a power loss is
 * the platform's part, which no test here can show.
 */
class OfflineCountryStoreSyncTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val directory: File
        get() = File(tempFolder.root, OfflineCountryStore.DIRECTORY_NAME)

    @Test
    fun aStagedArchiveIsSyncedAsItIsAndAMissingOneIsNotMade() {
        val store = OfflineCountryStore(directory)
        store.stage(BASEMAP)

        assertThat(store.syncStaged(BASEMAP)).isTrue()
        assertThat(store.stagedFileFor(BASEMAP).readBytes()).isEqualTo(BYTES)

        assertThat(store.syncStaged(EXTRAS)).isFalse()
        assertThat(store.stagedFileFor(EXTRAS).exists()).isFalse()
    }

    @Test
    fun aRefusedSyncLeavesDeletionToTheAttemptOwner() {
        val store = OfflineCountryStore(
            directory = directory,
            syncFile = { if (it.name == EXTRAS.fileName) throw SyncFailedException("No space left on device") }
        )
        store.stage(BASEMAP, EXTRAS)

        assertThat(listOf(BASEMAP, EXTRAS).map(store::syncStaged)).containsExactly(true, false).inOrder()

        assertThat(store.stagingDirectory.list()).asList().containsExactly(BASEMAP.fileName, EXTRAS.fileName)
    }

    @Test
    fun aFailedSecondMoveRestoresTheIndexedFileAndKeepsTheRepairStaged() {
        val store = OfflineCountryStore(directory)
        val earlier = InstalledCountryRecord(country = AUSTRIA, installedAtEpochMillis = 1L)
        store.writeInstalled(listOf(earlier))
        store.fileFor(BASEMAP).writeText("earlier")
        store.stage(BASEMAP)

        assertThrows(IOException::class.java) {
            store.install(listOf(BASEMAP, EXTRAS), keeping = listOf(earlier))
        }

        assertThat(store.readIndex()).isEqualTo(OfflineStoreList.Holding(listOf(earlier)))
        assertThat(store.fileFor(BASEMAP).readText()).isEqualTo("earlier")
        assertThat(store.stagedFileFor(BASEMAP).readBytes()).isEqualTo(BYTES)
    }

    @Test
    fun theFolderIsSyncedOnceEveryArchiveIsInPlaceAndAgainOnceTheIndexIs() {
        val steps = mutableListOf<List<String>>()
        val store = OfflineCountryStore(
            directory = directory,
            syncDirectory = { synced ->
                assertThat(synced).isEqualTo(directory)
                steps += synced.listFiles().orEmpty().filter(File::isFile).map(File::getName).sorted()
            }
        )
        store.stage(BASEMAP, EXTRAS)

        store.install(listOf(BASEMAP, EXTRAS))
        assertThat(steps).containsExactly(listOf(BASEMAP.fileName, EXTRAS.fileName))

        steps.clear()
        store.writeInstalled(listOf(InstalledCountryRecord(country = AUSTRIA, installedAtEpochMillis = 1L)))
        assertThat(steps).containsExactly(listOf(BASEMAP.fileName, EXTRAS.fileName, store.indexFile.name))

        steps.clear()
        store.writePending(listOf(PendingCountryDownload(AUSTRIA, listOf(OfflineFileRole.BASEMAP))))
        assertThat(steps).isEmpty()
    }

    private fun OfflineCountryStore.stage(vararg files: OfflineCountryFile) {
        prepare()
        files.forEach { stagedFileFor(it).writeBytes(BYTES) }
    }

    private companion object {
        val BYTES = byteArrayOf(1, 2, 3)
        val BASEMAP = archive(OfflineFileRole.BASEMAP, "AT-20261117.pmtiles")
        val EXTRAS = archive(OfflineFileRole.EXTRAS, "AT-extras-20261117.pmtiles")
        val AUSTRIA = OfflineCountry(
            id = "AT",
            build = "20261117",
            schema = 4,
            bounds = OfflineBounds(west = 9.5, south = 46.4, east = 17.0, north = 49.0),
            files = listOf(BASEMAP, EXTRAS)
        )

        fun archive(role: OfflineFileRole, name: String) = OfflineCountryFile(
            role = role,
            path = "countries/$name",
            byteCount = BYTES.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(BYTES),
            minimumZoom = 0,
            maximumZoom = 14
        )
    }
}
