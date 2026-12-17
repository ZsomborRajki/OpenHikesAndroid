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
                """<wpt lat="47.7186" lon="12.8319"><time>$PHOTO_TIME</time><name>PHOTO</name><sym>wAtEr</sym></wpt>""",
                """<wpt lat="47.7187" lon="12.8320"><time>$PHOTO_TIME</time><name>photo</name><sym> Summit </sym></wpt>"""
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
                """<wpt lat="47.7186" lon="12.8319"><time>$PHOTO_TIME</time><name>Summit cross</name><sym>photo</sym></wpt>""",
                """<wpt lat="47.7187" lon="12.8320"><time>$PHOTO_TIME</time><sym> PHOTO </sym></wpt>""",
                """<wpt lat="47.7188" lon="12.8321"><name>Photo</name><sym>Photo</sym></wpt>"""
            )
        )

        assertThat(track.photos).hasSize(2)
        assertThat(track.places).isEmpty()
    }

    @Test
    fun aTimedPhotoNameIsAPhotoWhenAnotherReaderDroppedOrReplacedTheSymbol() {
        val track = parse(
            waypoints(
                """<wpt lat="47.7186" lon="12.8319"><time>$PHOTO_TIME</time><name>Photo</name></wpt>""",
                """<wpt lat="47.7187" lon="12.8320"><time>$PHOTO_TIME</time><name> photo </name><sym>Scenic Area</sym></wpt>""",
                """<wpt lat="47.7188" lon="12.8321"><time>$PHOTO_TIME</time><name>Photo</name><sym></sym></wpt>"""
            )
        )

        assertThat(track.photos).hasSize(3)
        assertThat(track.places).isEmpty()
    }

    @Test
    fun aPhotoNameWithoutATimeIsAPlace() {
        val track = parse(
            waypoints(
                """<wpt lat="47.7186" lon="12.8319"><ele>640</ele><name>Photo</name><desc>Best view</desc></wpt>""",
                """<wpt lat="47.7187" lon="12.8320"><name>PHOTO</name><sym>Scenic Area</sym></wpt>"""
            )
        )

        assertThat(track.places.map { it.name }).containsExactly("Photo", "PHOTO").inOrder()
        assertThat(track.places[0].note).isEqualTo("Best view")
        assertThat(track.places[0].elevationMeters).isEqualTo(640.0)
        assertThat(track.places[1].symbol).isEqualTo("Scenic Area")
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun theIosAppsTranslatedPhotoNameIsReadLikeTheEnglishOne() {
        val decomposedHungarian = "Fotó"
        val track = parse(
            waypoints(
                """<wpt lat="47.7186" lon="12.8319"><time>$PHOTO_TIME</time><name>Foto</name></wpt>""",
                """<wpt lat="47.7187" lon="12.8320"><time>$PHOTO_TIME</time><name>$decomposedHungarian</name></wpt>""",
                """<wpt lat="47.7188" lon="12.8321"><time>$PHOTO_TIME</time><name>Фото</name><sym>Camera</sym></wpt>""",
                """<wpt lat="47.7189" lon="12.8322"><time>$PHOTO_TIME</time><name>Zdjęcie</name><sym>Water</sym></wpt>""",
                """<wpt lat="47.7190" lon="12.8323"><name>Foto</name></wpt>""",
                """<wpt lat="47.7191" lon="12.8324"><time>$PHOTO_TIME</time><name>Fotostopp</name></wpt>"""
            )
        )

        assertThat(track.photos.map { it.coordinate.latitude }).containsExactly(47.7186, 47.7187, 47.7188).inOrder()
        assertThat(track.places.map { it.name }).containsExactly("Zdjęcie", "Foto", "Fotostopp").inOrder()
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

    private fun parse(xml: String): GpxTrack =
        (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value

    private fun waypoints(vararg wpts: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"OtherApp\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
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
        const val PHOTO_TIME = "2026-07-10T08:01:00Z"
    }
}
