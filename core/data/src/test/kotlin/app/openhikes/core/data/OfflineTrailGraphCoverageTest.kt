package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TrailGraphCorridor
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.testing.pmtiles.PMTilesWriter
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Which downloaded areas reach a Trail Maker leg: an area installed or updated since the leg was
 * answered does, one elsewhere, one already open, and one removed do not.
 */
class OfflineTrailGraphCoverageTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val thumsee = TrailLegEnds(GeoCoordinate(47.7180, 12.8300), GeoCoordinate(47.7220, 12.8350))
    private val faraway = TrailLegEnds(GeoCoordinate(40.4100, -3.7100), GeoCoordinate(40.4150, -3.7050))

    private val store by lazy { OfflineCountryStore(tempFolder.newFolder("countries")).also { it.prepare() } }

    private fun regionsAlong(ends: TrailLegEnds): List<TrailGraphRegion> = TrailGraphCorridor.regionsCoveringRuns(
        runs = listOf(TrailGraphCorridor.corridorAlong(ends)),
        marginMeters = 0.0,
        maxRegions = TrailGraphProvider.MAX_ASSEMBLED_REGIONS
    )

    private fun area(
        id: String,
        build: String,
        holding: TrailLegEnds,
        routingPayload: String = "$id-$build"
    ): InstalledCountryRecord {
        val basemapBytes = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(z = 0, x = 0, y = 0, payload = id.encodeToByteArray()))
        )
        val routingBytes = PMTilesWriter.buildArchive(
            regionsAlong(holding).map { region ->
                PMTilesWriter.TileSpec(
                    z = region.zoom,
                    x = region.x,
                    y = region.y,
                    payload = routingPayload.encodeToByteArray()
                )
            }
        )
        val basemap = OfflineCountryFile(
            role = OfflineFileRole.BASEMAP,
            path = "countries/$id-$build.pmtiles",
            byteCount = basemapBytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(basemapBytes),
            minimumZoom = 0,
            maximumZoom = 14
        )
        val routing = OfflineCountryFile(
            role = OfflineFileRole.ROUTING,
            path = "countries/$id-routing-$build.pmtiles",
            byteCount = routingBytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(routingBytes),
            minimumZoom = 12,
            maximumZoom = 12
        )
        store.fileFor(basemap).writeBytes(basemapBytes)
        store.fileFor(routing).writeBytes(routingBytes)
        val country = OfflineCountry(
            id = id,
            build = build,
            schema = 4,
            bounds = OfflineBounds(west = -180.0, south = -85.0, east = 180.0, north = 85.0),
            files = listOf(basemap, routing)
        )
        return InstalledCountryRecord(country, installedAtEpochMillis = 1L)
    }

    @Test
    fun anAreaInstalledSinceALegWasAnsweredReachesItAndOneElsewhereDoesNot() = runTest {
        val archives = OfflineCountryArchives()
        val coverage = OfflineTrailGraphCoverage(archives, StandardTestDispatcher(testScheduler))
        val answeredAt = coverage.revisions.value
        val austria = area("AT", "20261201", holding = thumsee)

        archives.reopen(listOf(austria), store)

        assertThat(coverage.revisions.value).isGreaterThan(answeredAt)
        assertThat(coverage.gainedAlong(thumsee, sinceRevision = answeredAt)).isTrue()
        assertThat(coverage.gainedAlong(faraway, sinceRevision = answeredAt)).isFalse()
        assertThat(coverage.gainedAlong(thumsee, sinceRevision = coverage.revisions.value)).isFalse()

        val askedAgainAt = coverage.revisions.value
        archives.reopen(listOf(austria, area("ES", "20261201", holding = faraway)), store)

        assertThat(coverage.revisions.value).isGreaterThan(askedAgainAt)
        assertThat(coverage.gainedAlong(thumsee, sinceRevision = askedAgainAt)).isFalse()
        assertThat(coverage.gainedAlong(faraway, sinceRevision = askedAgainAt)).isTrue()
        archives.close()
    }

    @Test
    fun anUpdatedAreaReachesTheLegAgainAndARemovedOneDoesNot() = runTest {
        val archives = OfflineCountryArchives()
        val coverage = OfflineTrailGraphCoverage(archives, StandardTestDispatcher(testScheduler))
        archives.reopen(listOf(area("AT", "20261201", holding = thumsee)), store)
        val answeredAt = coverage.revisions.value

        archives.reopen(listOf(area("AT", "20270101", holding = thumsee)), store)

        assertThat(coverage.gainedAlong(thumsee, sinceRevision = answeredAt)).isTrue()

        val askedAgainAt = coverage.revisions.value
        archives.reopen(emptyList(), store)

        assertThat(coverage.revisions.value).isGreaterThan(askedAgainAt)
        assertThat(coverage.gainedAlong(thumsee, sinceRevision = askedAgainAt)).isFalse()
        archives.close()
    }

    @Test
    fun anAreaReopenedUnchangedReachesNothingAndOneRebuiltUnderTheSameNameDoes() = runTest {
        val archives = OfflineCountryArchives()
        val coverage = OfflineTrailGraphCoverage(archives, StandardTestDispatcher(testScheduler))
        archives.reopen(listOf(area("AT", "20261201", holding = thumsee)), store)
        val answeredAt = coverage.revisions.value

        archives.reopen(listOf(area("AT", "20261201", holding = thumsee)), store)

        assertThat(coverage.revisions.value).isGreaterThan(answeredAt)
        assertThat(coverage.gainedAlong(thumsee, sinceRevision = answeredAt)).isFalse()

        // The same file name with other contents, as a build made again on the same day.
        archives.reopen(listOf(area("AT", "20261201", holding = thumsee, routingPayload = "rebuilt")), store)

        assertThat(coverage.gainedAlong(thumsee, sinceRevision = answeredAt)).isTrue()
        archives.close()
    }
}
