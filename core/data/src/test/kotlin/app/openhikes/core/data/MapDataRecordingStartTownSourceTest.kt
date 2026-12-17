package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.RecordingStartTown
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileAddress
import app.openhikes.core.testing.PlaceLabelTileFixture
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapDataRecordingStartTownSourceTest {
    private val start = GeoCoordinate(latitude = 47.7150, longitude = 12.8650)
    private val tiles = RecordingStartTown.tilesAround(start)
    private val reichenhall = PlaceLabelTileFixture.Label("Bad Reichenhall", "town", 47.7223, 12.8761)

    @Test
    fun aDownloadedAreaNamesTheTownWithNothingSent() = runTest {
        val offline = FakeOfflineTiles(mapOf(tiles.first() to tileWith(tiles.first(), reichenhall)))
        val online = RecordingOnlineTiles()

        val town = source(offline, online).townName(start)

        assertThat(town).isEqualTo("Bad Reichenhall")
        // Every tile the start needs was looked for on the device first.
        assertThat(offline.read).containsExactlyElementsIn(tiles)
        // Only tiles no download holds were asked of the server.
        assertThat(online.asked).containsExactlyElementsIn(tiles.drop(1))
    }

    @Test
    fun withoutADownloadTheMapsOwnTilesNameTheTown() = runTest {
        val online = RecordingOnlineTiles(mapOf(tiles.first() to tileWith(tiles.first(), reichenhall)))

        assertThat(source(FakeOfflineTiles(), online).townName(start)).isEqualTo("Bad Reichenhall")
        assertThat(online.asked).containsExactlyElementsIn(tiles)
    }

    @Test
    fun withNoSignalOrUnderDataSaverThereIsNoTown() = runTest {
        // The tile client answers Offline without a request when the network policy refuses.
        val refused = RecordingOnlineTiles(failure = null)
        assertThat(source(FakeOfflineTiles(), refused).townName(start)).isNull()

        val failing = RecordingOnlineTiles(failure = IOException("timeout"))
        assertThat(source(FakeOfflineTiles(), failing).townName(start)).isNull()
    }

    @Test
    fun aLookupThatRunsOutOfTimeHasNoTownAndAsksNoMore() = runTest {
        val offline = FakeOfflineTiles(mapOf(tiles.first() to tileWith(tiles.first(), reichenhall)))
        val stalled = RecordingOnlineTiles(stalls = true)

        val town = source(offline, stalled).townName(start)

        assertThat(town).isNull()
        assertThat(currentTime).isEqualTo(MapDataRecordingStartTownSource.LOOKUP_TIMEOUT_MILLIS)
        // The first tile the server was asked for never came back, and no other was asked.
        assertThat(stalled.asked).containsExactly(tiles[1])
    }

    @Test
    fun uiTestsReadNothing() = runTest {
        val offline = FakeOfflineTiles(mapOf(tiles.first() to tileWith(tiles.first(), reichenhall)))
        val online = RecordingOnlineTiles()

        val town = source(offline, online, LaunchConfig(isUiTesting = true)).townName(start)

        assertThat(town).isNull()
        assertThat(offline.read).isEmpty()
        assertThat(online.asked).isEmpty()
    }

    @Test
    fun theTownIsNamedInTheHikersLanguageWhereTheMapHasIt() = runTest {
        val vienna = PlaceLabelTileFixture.Label(
            "Wien",
            "city",
            48.2083,
            16.3725,
            names = mapOf("name:hu" to "Bécs")
        )
        val stephansplatz = GeoCoordinate(latitude = 48.2085, longitude = 16.3730)
        val own = RecordingStartTown.tilesAround(stephansplatz).first()
        val offline = FakeOfflineTiles(mapOf(own to tileWith(own, vienna)))

        val town = source(offline, RecordingOnlineTiles(), language = "hu").townName(stephansplatz)

        assertThat(town).isEqualTo("Bécs")
    }

    private fun TestScope.source(
        offline: FakeOfflineTiles,
        online: RecordingOnlineTiles,
        launchConfig: LaunchConfig = LaunchConfig(),
        language: String = "en"
    ) = MapDataRecordingStartTownSource(
        offlineArchives = offline,
        fetchOnline = online::fetch,
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        language = { language }
    )

    private fun tileWith(address: TileAddress, vararg labels: PlaceLabelTileFixture.Label): ByteArray =
        PlaceLabelTileFixture.tileBytes(address, *labels)

    private class FakeOfflineTiles(private val tiles: Map<TileAddress, ByteArray> = emptyMap()) :
        OfflineTileArchiveSource {
        val read = CopyOnWriteArrayList<TileAddress>()
        override val archiveRevision: StateFlow<Long> = MutableStateFlow(1L)
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(15)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(15)

        override fun readBasemapTile(address: TileAddress): ByteArray? {
            read.add(address)
            return tiles[address]
        }

        override fun readExtrasTile(address: TileAddress): ByteArray? = null

        override fun containsTile(address: TileAddress): Boolean = address in tiles
    }

    private class RecordingOnlineTiles(
        private val tiles: Map<TileAddress, ByteArray> = emptyMap(),
        private val failure: IOException? = null,
        private val stalls: Boolean = false
    ) {
        val asked = CopyOnWriteArrayList<TileAddress>()

        suspend fun fetch(address: TileAddress): ByteArray? {
            asked.add(address)
            failure?.let { throw it }
            if (stalls) awaitCancellation()
            return tiles[address]
        }
    }
}
