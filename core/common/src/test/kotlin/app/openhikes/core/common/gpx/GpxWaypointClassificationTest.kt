package app.openhikes.core.common.gpx

import app.openhikes.core.common.photos.HikeArchiveReader
import app.openhikes.core.common.photos.HikePhotoArchiveBuilder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPoint
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Telling a place from a photo marker among a file's `<wpt>`s (#191). */
class GpxWaypointClassificationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun exportedSpringNamedPhotoComesBackAsAPlaceBesideARealPhoto() {
        val track = parse(GpxExporter.exportXml(springHike()))

        val spring = track.places.single()
        assertThat(spring.name).isEqualTo("Photo")
        assertThat(spring.symbol).isEqualTo("Water")
        assertThat(spring.note).isEqualTo("Beside the hut")
        assertThat(spring.coordinate).isEqualTo(GeoCoordinate(47.7187, 12.8321))
        assertThat(spring.elevationMeters).isEqualTo(812.5)
        assertThat(spring.osm?.elementKey).isEqualTo("node/4242")
        val photo = track.photos.single()
        assertThat(photo.capturedAtEpochMillis).isEqualTo(START + 60_000L)
        assertThat(photo.coordinate).isEqualTo(GeoCoordinate(47.7185, 12.8318))
    }

    @Test
    fun aPlaceSymbolWinsOverThePhotoNameEvenOnATimedWaypointInAnyCase() {
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>PHOTO</name><sym>wAtEr</sym>"""),
                wpt(47.7187, """$TIMED<name>photo</name><sym> Summit </sym>""")
            )
        )

        assertThat(track.places.map { it.name }).containsExactly("PHOTO", "photo").inOrder()
        assertThat(track.places.map { it.symbol }).containsExactly("wAtEr", "Summit").inOrder()
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun thePhotoSymbolStaysAPhotoWhateverTheNameAndNeedsItsTime() {
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>Summit cross</name><sym>photo</sym>"""),
                wpt(47.7187, """$TIMED<sym> PHOTO </sym>"""),
                wpt(47.7188, """<name>Photo</name><sym>Photo</sym>""")
            )
        )

        assertThat(track.photos).hasSize(2)
        assertThat(track.places).isEmpty()
    }

    @Test
    fun aTimedPhotoNameIsAPhotoWhenAnotherReaderDroppedOrReplacedTheSymbol() {
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>Photo</name>"""),
                wpt(47.7187, """$TIMED<name> photo </name><sym>Scenic Area</sym>"""),
                wpt(47.7188, """$TIMED<name>Photo</name><sym></sym>""")
            )
        )

        assertThat(track.photos).hasSize(3)
        assertThat(track.places).isEmpty()
    }

    /** The false time is dropped, but the file still gave one, which is what tells a photo from a place. */
    @Test
    fun aPhotoNameBesideAPlaceholderTimeIsStillAPhoto() {
        val placeholder = "<time>1970-01-01T00:00:00Z</time>"
        val track = parse(
            waypoints(
                wpt(47.7186, "$placeholder<name>Photo</name><link href=\"Photos/photo-1.jpeg\"/>"),
                wpt(47.7187, "$placeholder<name>Photo</name><sym>Scenic Area</sym>"),
                wpt(47.7188, "$placeholder<name>Photo</name><sym>Water</sym>"),
                wpt(47.7189, "$placeholder<name>Hut</name>")
            )
        )

        assertThat(track.photos.map { it.archiveHref to it.capturedAtEpochMillis })
            .containsExactly("Photos/photo-1.jpeg" to null, null to null).inOrder()
        assertThat(track.places.map { it.name }).containsExactly("Photo", "Hut").inOrder()
    }

    @Test
    fun aPhotoNameWithoutATimeIsAPlace() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<ele>640</ele><name>Photo</name><desc>Best view</desc>"""),
                wpt(47.7187, """<name>PHOTO</name><sym>Scenic Area</sym>""")
            )
        )

        assertThat(track.places.map { it.name }).containsExactly("Photo", "PHOTO").inOrder()
        assertThat(track.places[0].note).isEqualTo("Best view")
        assertThat(track.places[0].elevationMeters).isEqualTo(640.0)
        assertThat(track.places[1].symbol).isEqualTo("Scenic Area")
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun anotherLanguagesWordForPhotoIsAPlaceKeepingItsNameAndNote() {
        val decomposedHungarian = "Fot\u006F\u0301"
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>Foto</name><desc>Wasserfall</desc>"""),
                wpt(47.7187, """$TIMED<name>$decomposedHungarian</name>"""),
                wpt(47.7188, """$TIMED<name>Фото</name><sym>Camera</sym>"""),
                wpt(47.7189, """$TIMED<name>Fotostopp</name>""")
            )
        )

        assertThat(track.places.map { it.name })
            .containsExactly("Foto", decomposedHungarian, "Фото", "Fotostopp").inOrder()
        assertThat(track.places[0].note).isEqualTo("Wasserfall")
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun timedPlacesFromOtherAppsStayPlacesWhateverTheirSymbol() {
        val track = parse(
            waypoints(
                wpt(
                    47.7186,
                    "$TIMED<name>Quelle</name><cmt>Trinkwasser</cmt><desc>Trinkwasser</desc>" +
                        "<sym>Flag, Blue</sym><extensions><gpxx:WaypointExtension/></extensions>"
                ),
                wpt(
                    47.7187,
                    "$TIMED<name>Bild</name><desc>Aussicht</desc><type>Viewpoint</type>" +
                        "<extensions><osmand:icon>special_photo_camera</osmand:icon></extensions>"
                ),
                wpt(47.7188, """$TIMED<name>Hut</name><sym>Lodging</sym>"""),
                wpt(47.7189, """$TIMED<name>Spring</name><sym></sym>"""),
                wpt(47.7190, """<name>Photo stop</name>""")
            )
        )

        assertThat(track.places.map { it.name to it.note }).containsExactly(
            "Quelle" to "Trinkwasser",
            "Bild" to "Aussicht",
            "Hut" to "",
            "Spring" to "",
            "Photo stop" to ""
        ).inOrder()
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun aSharedHikeZipKeepsTheSpringNamedPhotoAndItsPicture() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val archive = HikePhotoArchiveBuilder.build(
            hike = springHike(),
            readPhotoBytes = { jpeg },
            zoneId = ZoneOffset.UTC
        )
        val read = HikeArchiveReader.read(ByteArrayInputStream(archive.zipBytes), temporaryFolder.newFolder("staging"))
        val contents = (read as GpxParseResult.Success).value

        val track = parse(contents.gpxBytes.decodeToString())

        assertThat(track.places.map { it.name to it.note }).containsExactly("Photo" to "Beside the hut")
        val photo = track.photos.single()
        assertThat(photo.archiveHref).isEqualTo("Photos/photo-1.jpeg")
        assertThat(contents.photoFileFor(photo.archiveHref!!)?.readBytes()).isEqualTo(jpeg)
    }

    private fun wpt(latitude: Double, body: String): String = """<wpt lat="$latitude" lon="12.8320">$body</wpt>"""

    private fun parse(xml: String): GpxTrack =
        (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value

    private fun waypoints(vararg wpts: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"OtherApp\" xmlns=\"http://www.topografix.com/GPX/1/1\"")
        append(" xmlns:gpxx=\"http://www.garmin.com/xmlschemas/GpxExtensions/v3\"")
        append(" xmlns:osmand=\"https://osmand.net\">\n")
        wpts.forEach { append(it).append('\n') }
        append("<trk><trkseg>\n")
        append("<trkpt lat=\"47.7184\" lon=\"12.8317\"><time>2026-07-10T08:00:00Z</time></trkpt>\n")
        append("<trkpt lat=\"47.7192\" lon=\"12.8325\"><time>2026-07-10T08:05:00Z</time></trkpt>\n")
        append("</trkseg></trk>\n")
        append("</gpx>\n")
    }

    private fun springHike(): Hike {
        val hikeId = HikeId("spring-named-photo")
        return Hike(
            id = hikeId,
            title = "Thumsee Loop",
            distanceMeters = 500.0,
            dateEpochMillis = START,
            route = listOf(
                RouteCoordinate(47.7180, 12.8310, timestampEpochMillis = START),
                RouteCoordinate(47.7195, 12.8330, timestampEpochMillis = START + 300_000L)
            ),
            places = listOf(
                TrailPoint(
                    id = "spring",
                    hikeId = hikeId,
                    coordinate = GeoCoordinate(47.7187, 12.8321),
                    elevationMeters = 812.5,
                    name = "Photo",
                    symbol = "Water",
                    note = "Beside the hut",
                    osm = TrailPlaceOsm(elementType = "node", elementId = 4242L)
                )
            ),
            photos = listOf(
                HikePhoto(
                    id = "anchored",
                    hikeId = hikeId,
                    capturedAtEpochMillis = START + 60_000L,
                    coordinate = GeoCoordinate(47.7185, 12.8318)
                )
            )
        )
    }

    private companion object {
        val START: Long = Instant.parse("2026-07-10T08:00:00Z").toEpochMilli()
        const val TIMED = "<time>2026-07-10T08:01:00Z</time>"
    }
}
