package app.openhikes.core.common.gpx

import app.openhikes.core.model.GpxFileContents
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.testing.EnglishHikeTitleWords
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

        val both = GpxTrackPicker.pick(contents, "alps-week.gpx", { setOf(0, 2) }, EnglishHikeTitleWords, limits)
            as GpxParseResult.Success
        val lastOnly = GpxTrackPicker.pick(contents, "alps-week.gpx", { setOf(2) }, EnglishHikeTitleWords, limits)
            as GpxParseResult.Success

        assertThat(both.value.tracks.map { track -> track.track.places.map { it.name } })
            .containsExactly(listOf("Hut"), emptyList<String>())
            .inOrder()
        assertThat(both.value.placesPastLimit).isEqualTo(1)
        assertThat(lastOnly.value.tracks.single().track.places.map { it.name }).containsExactly("Spring")
        assertThat(lastOnly.value.placesPastLimit).isEqualTo(0)
    }

    @Test
    fun aOneTrackFileCountsPlacesAndPhotoMarkersPastTheirOwnCaps() = runTest {
        val atTheCaps = pick(crowded(places = 200, photoMarkers = 200), "crowded.gpx", GpxTrackChooser.EveryTrack)
        val placesOver = pick(crowded(places = 201, photoMarkers = 0), "crowded.gpx", GpxTrackChooser.EveryTrack)
        val photosOver = pick(crowded(places = 0, photoMarkers = 201), "crowded.gpx", GpxTrackChooser.EveryTrack)
        val bothOver = pick(crowded(places = 201, photoMarkers = 201), "crowded.gpx", GpxTrackChooser.EveryTrack)

        assertThat(atTheCaps.keptCounts()).isEqualTo(200 to 200)
        assertThat(atTheCaps.placesPastLimit to atTheCaps.photoMarkersPastLimit).isEqualTo(0 to 0)
        assertThat(placesOver.keptCounts()).isEqualTo(200 to 0)
        assertThat(placesOver.placesPastLimit to placesOver.photoMarkersPastLimit).isEqualTo(1 to 0)
        // A photo marker has an allowance of its own: one past it is never a place past the other.
        assertThat(photosOver.keptCounts()).isEqualTo(0 to 200)
        assertThat(photosOver.placesPastLimit to photosOver.photoMarkersPastLimit).isEqualTo(0 to 1)
        assertThat(bothOver.keptCounts()).isEqualTo(200 to 200)
        assertThat(bothOver.placesPastLimit to bothOver.photoMarkersPastLimit).isEqualTo(1 to 1)
        assertThat(bothOver.waypointsOffTrack).isEqualTo(0)

        val imported = bothOver.result(listOf(sampleSummary()))
        assertThat(imported.placesPastLimit to imported.photoMarkersPastLimit).isEqualTo(1 to 1)
        // An import that kept nothing left nothing out.
        val keptNothing = bothOver.result(emptyList())
        assertThat(keptNothing.placesPastLimit to keptNothing.photoMarkersPastLimit).isEqualTo(0 to 0)
    }

    @Test
    fun aWaypointTheParseCouldNotPlaceIsNeverCountedAsPastTheCap() = runTest {
        val pick = pick(
            crowded(places = 200, photoMarkers = 0, unreadablePlaces = 3),
            "crowded.gpx",
            GpxTrackChooser.EveryTrack
        )

        assertThat(pick.keptCounts()).isEqualTo(200 to 0)
        assertThat(pick.placesPastLimit).isEqualTo(0)
        assertThat(pick.photoMarkersPastLimit).isEqualTo(0)
    }

    @Test
    fun photoMarkersPastTheCapAreAskedAboutAndCountedOnTheChosenTracksAlone() = runTest {
        val limits = GpxImportLimits(maxPhotos = 1)
        val contents = (GpxParser.parseContents(TWO_DAYS_OF_PHOTOS, limits) as GpxParseResult.Success).value
        val asked = mutableListOf<GpxTrackChoiceQuestion>()

        val both = GpxTrackPicker.pick(contents, "photos.gpx", { question ->
            asked += question
            question.allTrackIndices
        }, EnglishHikeTitleWords, limits) as GpxParseResult.Success
        val secondOnly = GpxTrackPicker.pick(contents, "photos.gpx", { setOf(1) }, EnglishHikeTitleWords, limits)
            as GpxParseResult.Success

        val question = asked.single()
        assertThat(question.tracks.map { it.photoCount }).containsExactly(1, 1).inOrder()
        assertThat(question.tracks.map { it.placeCount }).containsExactly(0, 0).inOrder()
        assertThat(question.photoMarkersPastLimit(setOf(0, 1))).isEqualTo(1)
        assertThat(question.photoMarkersPastLimit(setOf(1))).isEqualTo(0)
        assertThat(question.placesPastLimit(setOf(0, 1))).isEqualTo(0)
        assertThat(both.value.photoMarkersPastLimit).isEqualTo(1)
        assertThat(both.value.placesPastLimit).isEqualTo(0)
        assertThat(secondOnly.value.tracks.single().track.photos).hasSize(1)
        assertThat(secondOnly.value.photoMarkersPastLimit).isEqualTo(0)
    }

    @Test
    fun theTrackChoiceSaysTheSameCountsTheImportThenLeavesOutForEveryChoice() = runTest {
        // Places and photo markers split between two days: 201 of each over both, 200 over both.
        listOf(101 to 100, 100 to 100).forEach { (dayOne, dayTwo) ->
            val bytes = twoDays(dayOne = dayOne, dayTwo = dayTwo)
            val contents = (GpxParser.parseContents(bytes) as GpxParseResult.Success).value
            val question = GpxTrackPicker.question(contents, "two-days.gpx", EnglishHikeTitleWords)
            assertThat(question.tracks.map { it.placeCount }).containsExactly(dayOne, dayTwo).inOrder()
            assertThat(question.tracks.map { it.photoCount }).containsExactly(dayOne, dayTwo).inOrder()

            listOf(setOf(0), setOf(1), setOf(0, 1)).forEach { chosen ->
                val picked = GpxTrackPicker.pick(contents, "two-days.gpx", { chosen }, EnglishHikeTitleWords)
                val pick = (picked as GpxParseResult.Success).value
                val left = pick.result(listOf(sampleSummary()))

                assertThat(left.placesPastLimit).isEqualTo(question.placesPastLimit(chosen))
                assertThat(left.photoMarkersPastLimit).isEqualTo(question.photoMarkersPastLimit(chosen))
                assertThat(pick.keptCounts().first + left.placesPastLimit)
                    .isEqualTo(question.tracks.filter { it.index in chosen }.sumOf { it.placeCount })
            }
            val both = pick(twoDays(dayOne = dayOne, dayTwo = dayTwo), "two-days.gpx", GpxTrackChooser.EveryTrack)
            val overTheCaps = dayOne + dayTwo - GpxImportLimits.STANDARD_MAX_PLACES
            assertThat(both.placesPastLimit to both.photoMarkersPastLimit).isEqualTo(overTheCaps to overTheCaps)
            assertThat(both.keptCounts()).isEqualTo(200 to 200)
        }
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

        val result = GpxTrackPicker.pick(contents, "points.gpx", GpxTrackChooser.EveryTrack, EnglishHikeTitleWords)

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
        return (GpxTrackPicker.pick(contents, fileName, chooser, EnglishHikeTitleWords) as GpxParseResult.Success).value
    }

    private fun GpxTrackPick.keptCounts(): Pair<Int, Int> =
        tracks.sumOf { it.track.places.size } to tracks.sumOf { it.track.photos.size }

    private fun sampleSummary() = HikeSummary(
        id = HikeId("crowded"),
        title = "crowded",
        distanceMeters = 0.0,
        durationSeconds = null,
        dateEpochMillis = 0L,
        tintHex = "#000000"
    )

    private fun crowded(places: Int, photoMarkers: Int, unreadablePlaces: Int = 0): ByteArray {
        val placeWaypoints = (1..places).joinToString("") { index ->
            """<wpt lat="47.6310" lon="12.8600"><name>Place $index</name></wpt>"""
        }
        val unreadable = (1..unreadablePlaces).joinToString("") { index ->
            """<wpt lat="123.0" lon="12.8600"><name>Nowhere $index</name></wpt>"""
        }
        val photoWaypoints = (1..photoMarkers).joinToString("") {
            """<wpt lat="47.6310" lon="12.8600"><time>2026-07-01T08:00:00Z</time><sym>Photo</sym></wpt>"""
        }
        return """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              $placeWaypoints$unreadable$photoWaypoints
              <trk><trkseg>
                <trkpt lat="47.6300" lon="12.8600"/><trkpt lat="47.6320" lon="12.8600"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
    }

    private fun twoDays(dayOne: Int, dayTwo: Int): ByteArray {
        fun marks(count: Int, lat: String, day: String) = (1..count).joinToString("") { index ->
            """<wpt lat="$lat" lon="12.8600"><name>$day place $index</name></wpt>""" +
                """<wpt lat="$lat" lon="12.8600"><time>2026-07-0${day.last()}T08:00:00Z</time><sym>Photo</sym></wpt>"""
        }
        return """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              ${marks(dayOne, "47.6310", "Day 1")}${marks(dayTwo, "47.8010", "Day 2")}
              <trk><name>Day 1</name><trkseg>
                <trkpt lat="47.6300" lon="12.8600"/><trkpt lat="47.6320" lon="12.8600"/>
              </trkseg></trk>
              <trk><name>Day 2</name><trkseg>
                <trkpt lat="47.8000" lon="12.8600"/><trkpt lat="47.8020" lon="12.8600"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
    }

    private companion object {
        val ONE_TRACK = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><trkseg>
                <trkpt lat="47.6300" lon="12.8600"/><trkpt lat="47.6320" lon="12.8600"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val TWO_DAYS_OF_PHOTOS = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="47.6310" lon="12.8600"><time>2026-07-01T07:30:00Z</time><sym>Photo</sym></wpt>
              <wpt lat="47.8010" lon="12.9000"><time>2026-07-02T07:30:00Z</time><sym>Photo</sym></wpt>
              <trk><name>Day 1</name><trkseg>
                <trkpt lat="47.6300" lon="12.8600"/><trkpt lat="47.6320" lon="12.8600"/>
              </trkseg></trk>
              <trk><name>Day 2</name><trkseg>
                <trkpt lat="47.8000" lon="12.9000"/><trkpt lat="47.8020" lon="12.9000"/>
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
