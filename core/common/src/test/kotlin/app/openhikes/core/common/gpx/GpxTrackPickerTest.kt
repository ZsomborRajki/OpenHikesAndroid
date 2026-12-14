package app.openhikes.core.common.gpx

import app.openhikes.core.model.GpxFileContents
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackChooser
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class GpxTrackPickerTest {
    @Test
    fun aOneTrackFileIsNeverAskedAboutAndKeepsItsPlainTitle() = runTest {
        val asked = mutableListOf<GpxTrackChoiceQuestion>()

        val pick = pick(ONE_TRACK, "thumsee.gpx") { question ->
            asked += question
            emptySet()
        }

        assertThat(asked).isEmpty()
        assertThat(pick.tracks.map { it.title }).containsExactly("thumsee")
        assertThat(pick.offeredTrackCount).isEqualTo(1)
    }

    @Test
    fun aThreeTrackFileAsksOnceWithEachTrackAndKeepsTheChosenInFileOrder() = runTest {
        val asked = mutableListOf<GpxTrackChoiceQuestion>()

        val pick = pick(THREE_DAY_TRIP, "alps-week.gpx") { question ->
            asked += question
            setOf(2, 1)
        }

        val question = asked.single()
        assertThat(question.fileName).isEqualTo("alps-week.gpx")
        assertThat(question.tracks.map { it.title })
            .containsExactly("Day 1", "alps-week, Track 2", "Day 3")
            .inOrder()
        assertThat(question.tracks.map { it.pointCount }).containsExactly(2, 3, 2).inOrder()
        assertThat(question.tracks.map { it.placeCount }).containsExactly(1, 0, 1).inOrder()
        assertThat(question.tracks.first().startTimeEpochMillis).isEqualTo(1_782_889_200_000L)
        assertThat(question.waypointsOffTrack).isEqualTo(1)

        // In the file's order, whatever order they were answered in; the unnamed one is named for
        // the file and its place in it, so two unnamed days are never two identical hikes.
        assertThat(pick.tracks.map { it.title }).containsExactly("alps-week, Track 2", "Day 3").inOrder()
        assertThat(pick.tracks.last().track.places.map { it.name }).containsExactly("Spring")
        assertThat(pick.offeredTrackCount).isEqualTo(3)
        assertThat(pick.waypointsOffTrack).isEqualTo(1)
        assertThat(pick.placesPastLimit).isEqualTo(0)
    }

    @Test
    fun choosingNoTrackKeepsNothing() = runTest {
        val pick = pick(THREE_DAY_TRIP, "alps-week.gpx") { emptySet() }

        assertThat(pick.tracks).isEmpty()
        assertThat(pick.offeredTrackCount).isEqualTo(3)
    }

    @Test
    fun answersForTracksTheFileDoesNotHaveAreIgnored() = runTest {
        val pick = pick(THREE_DAY_TRIP, "alps-week.gpx") { setOf(-1, 0, 9) }

        assertThat(pick.tracks.map { it.title }).containsExactly("Day 1")
    }

    @Test
    fun everyTrackChooserKeepsEveryTrack() = runTest {
        val pick = pick(THREE_DAY_TRIP, "alps-week.gpx", GpxTrackChooser.EveryTrack)

        assertThat(pick.tracks.map { it.title })
            .containsExactly("Day 1", "alps-week, Track 2", "Day 3")
            .inOrder()
    }

    @Test
    fun placesPastTheCapAreCountedOnTheChosenTracksAlone() = runTest {
        val limits = GpxImportLimits(maxPlaces = 1)
        val contents = (GpxParser.parseContents(THREE_DAY_TRIP, limits) as GpxParseResult.Success).value

        val both = (GpxTrackPicker.pick(contents, "alps-week.gpx", { setOf(0, 2) }, limits) as GpxParseResult.Success)
        val lastOnly = (GpxTrackPicker.pick(contents, "alps-week.gpx", { setOf(2) }, limits) as GpxParseResult.Success)

        assertThat(both.value.tracks.map { track -> track.track.places.map { it.name } })
            .containsExactly(listOf("Hut"), emptyList<String>())
            .inOrder()
        assertThat(both.value.placesPastLimit).isEqualTo(1)
        assertThat(lastOnly.value.tracks.single().track.places.map { it.name }).containsExactly("Spring")
        assertThat(lastOnly.value.placesPastLimit).isEqualTo(0)
    }

    @Test
    fun aFileWhoseEveryTrackIsOnePointIsTooShort() = runTest {
        val gpx = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><trkseg><trkpt lat="47.6300" lon="12.8600"/></trkseg></trk>
              <trk><trkseg><trkpt lat="47.7000" lon="12.8800"/></trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
        val contents = (GpxParser.parseContents(gpx) as GpxParseResult.Success).value

        val result = GpxTrackPicker.pick(contents, "points.gpx", GpxTrackChooser.EveryTrack)

        assertThat(result).isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_SHORT))
    }

    @Test
    fun unnamedTracksAreNumberedByTheirPlaceInTheFileAfterAnUnusableOne() = runTest {
        // The first track is a lone point and is never offered; the two after it are unnamed.
        val gpx = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><trkseg><trkpt lat="47.6300" lon="12.8600"/></trkseg></trk>
              <trk><trkseg>
                <trkpt lat="47.7000" lon="12.8800"/><trkpt lat="47.7020" lon="12.8800"/>
              </trkseg></trk>
              <trk><trkseg>
                <trkpt lat="47.8000" lon="12.9000"/><trkpt lat="47.8020" lon="12.9000"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
        val asked = mutableListOf<GpxTrackChoiceQuestion>()

        val pick = pick(gpx, "trip.gpx") { question ->
            asked += question
            setOf(0)
        }

        assertThat(asked.single().tracks.map { it.title })
            .containsExactly("trip, Track 2", "trip, Track 3")
            .inOrder()
        // The answer still names the offered track, whatever number its title shows.
        assertThat(pick.tracks.map { it.title }).containsExactly("trip, Track 2")
        assertThat(pick.tracks.single().track.route.first().latitude).isEqualTo(47.7)
    }

    private suspend fun pick(bytes: ByteArray, fileName: String, chooser: GpxTrackChooser): GpxTrackPick {
        val contents: GpxFileContents = (GpxParser.parseContents(bytes) as GpxParseResult.Success).value
        return (GpxTrackPicker.pick(contents, fileName, chooser) as GpxParseResult.Success).value
    }

    private companion object {
        val ONE_TRACK = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><trkseg>
                <trkpt lat="47.6300" lon="12.8600"/><trkpt lat="47.6320" lon="12.8600"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val THREE_DAY_TRIP = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="47.6310" lon="12.8600"><name>Hut</name></wpt>
              <wpt lat="47.8010" lon="12.9000"><name>Spring</name></wpt>
              <wpt lat="46.0000" lon="10.0000"><name>Far viewpoint</name></wpt>
              <trk><name>Day 1</name><trkseg>
                <trkpt lat="47.6300" lon="12.8600"><time>2026-07-01T07:00:00Z</time></trkpt>
                <trkpt lat="47.6320" lon="12.8600"><time>2026-07-01T08:00:00Z</time></trkpt>
              </trkseg></trk>
              <trk><trkseg>
                <trkpt lat="47.7000" lon="12.8800"/><trkpt lat="47.7010" lon="12.8800"/>
                <trkpt lat="47.7020" lon="12.8800"/>
              </trkseg></trk>
              <trk><name>Day 3</name><trkseg>
                <trkpt lat="47.8000" lon="12.9000"/><trkpt lat="47.8020" lon="12.9000"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
    }
}
