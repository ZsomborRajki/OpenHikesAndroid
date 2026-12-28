package app.openhikes.core.common.gpx

import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.test.runTest
import org.junit.Test

class GpxSourceSelectionTest {
    @Test
    fun aPlannedRouteSuppliesItsNameAndLineWhenTheTrackHasOnlyIsolatedPoints() = runTest {
        val isolated = listOf(
            "<trkseg>$FIRST</trkseg>",
            "<trkseg>$FIRST</trkseg><trkseg>$SECOND</trkseg>",
            """<trkseg>$FIRST<trkpt lat="0" lon="0"/></trkseg>"""
        )
        for (segments in isolated) {
            val result = pick("$PLANNED<trk><name>Stray</name>$segments</trk>")
            val picked = (result as GpxParseResult.Success).value.tracks.single()

            assertWithMessage(segments).that(picked.title).isEqualTo("Planned")
            assertThat(picked.track.route.map { it.latitude }).containsExactly(47.0, 47.01).inOrder()
        }
    }

    @Test
    fun aLoneTrackPointWithoutARouteIsStillTooShort() = runTest {
        val result = pick("<trk><trkseg>$FIRST</trkseg></trk>")

        assertThat(result).isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_SHORT))
    }

    @Test
    fun aTrackWithALineAfterAPauseStillTakesPrecedenceOverAPlannedRoute() = runTest {
        val recorded = "<trk><name>Recorded</name><trkseg>$FIRST</trkseg><trkseg>$FIRST$SECOND</trkseg></trk>"
        val track = (pick(PLANNED + recorded) as GpxParseResult.Success).value.tracks.single().track

        assertThat(track.name).isEqualTo("Recorded")
        assertThat(track.route).hasSize(3)
        assertThat(track.route[1].boundary).isEqualTo(RouteBoundary.PAUSED)
    }

    private suspend fun pick(body: String): GpxParseResult<GpxTrackPick> {
        val file = """<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">$body</gpx>"""
        val parsed = GpxParser.parseContentsForImport(file.encodeToByteArray(), nowEpochMillis = 0L)
        val contents = (parsed as GpxParseResult.Success).value
        return GpxTrackPicker.pick(contents, "trip.gpx", GpxTrackChooser.EveryTrack, EnglishHikeTitleWords)
    }

    private companion object {
        const val PLANNED = """<rte><name>Planned</name><rtept lat="47" lon="11"/><rtept lat="47.01" lon="11"/></rte>"""
        const val FIRST = """<trkpt lat="47.02" lon="11"/>"""
        const val SECOND = """<trkpt lat="47.03" lon="11"/>"""
    }
}
