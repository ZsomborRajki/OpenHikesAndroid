package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TileAddress
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A tile along a border, which both neighboring areas hold. */
class OfflineCountrySharedTileTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val store by lazy { OfflineCountryStore(tempFolder.root) }
    private val archives = OfflineCountryArchives()

    @After
    fun tearDown() = archives.close()

    @Test
    fun theNewerBuildDrawsIt() {
        val older = area("AT", build = "20261117")
        val newer = area("SI", build = "20261201")

        for (records in listOf(listOf(older, newer), listOf(newer, older))) {
            archives.reopen(records, store)
            assertThat(archives.readBasemapTile(SHARED)?.decodeToString()).isEqualTo("SI basemap")
            assertThat(archives.readExtrasTile(SHARED)?.decodeToString()).isEqualTo("SI extras")
        }
    }

    @Test
    fun ofTwoAreasOfOneBuildTheSameOneAlwaysDrawsIt() {
        val austria = area("AT", build = "20261201")
        val slovenia = area("SI", build = "20261201")

        for (records in listOf(listOf(austria, slovenia), listOf(slovenia, austria))) {
            archives.reopen(records, store)
            assertThat(archives.readBasemapTile(SHARED)?.decodeToString()).isEqualTo("AT basemap")
        }
    }

    private fun area(id: String, build: String): InstalledCountryRecord {
        val files = listOf(OfflineFileRole.BASEMAP, OfflineFileRole.EXTRAS).map { role ->
            val bytes = PMTilesWriter.buildArchive(
                tiles = listOf(
                    PMTilesWriter.TileSpec(SHARED.z, SHARED.x, SHARED.y, "$id ${role.wireName}".encodeToByteArray())
                )
            )
            val name = if (role == OfflineFileRole.BASEMAP) id else "$id-${role.wireName}"
            OfflineCountryFile(
                role = role,
                path = "countries/$name-$build.pmtiles",
                byteCount = bytes.size.toLong(),
                sha256 = "",
                minimumZoom = SHARED.z,
                maximumZoom = SHARED.z
            ).also { store.fileFor(it).writeBytes(bytes) }
        }
        val country = OfflineCountry(
            id = id,
            build = build,
            schema = 4,
            bounds = OfflineBounds(west = 9.5, south = 45.4, east = 17.2, north = 49.0),
            files = files
        )
        return InstalledCountryRecord(country, installedAtEpochMillis = 1L)
    }

    private companion object {
        val SHARED = TileAddress(z = 14, x = 8_770, y = 5_710)
    }
}
