package app.openhikes.core.common.gpx

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.LibraryFootprint
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.parseSingle
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GpxExporterAntimeridianTest {
    @Test
    fun writesTrackPointsPlacesAndPhotosOnPlus180AsMinus180() {
        val hike = dateLineHike()

        val xml = GpxExporter.exportXml(hike, photoArchivePaths = mapOf(PHOTO_ID to "photos/p1.jpeg"))

        assertThat(xml).doesNotContain("lon=\"180.0000000\"")
        val longitudes = LON_ATTRIBUTE.findAll(xml).map { it.groupValues[1] }.toList()
        assertThat(longitudes).containsExactly(
            // Place, photo waypoint, then the track in order.
            "-180.0000000",
            "-180.0000000",
            "179.9990000",
            "-180.0000000",
            "-180.0000000",
            "179.9999999",
            "-180.0000000",
            "-179.9990000"
        ).inOrder()
    }

    @Test
    fun reimportKeepsEveryPointPlaceAndPhotoWithDistanceAndBounds() {
        val hike = dateLineHike()
        val xml = GpxExporter.exportXml(hike, photoArchivePaths = mapOf(PHOTO_ID to "photos/p1.jpeg"))

        val reparsed = (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value

        assertThat(reparsed.route).hasSize(hike.route.size)
        assertThat(reparsed.route.map { it.longitude })
            .containsExactly(179.999, -180.0, -180.0, 179.9999999, -180.0, -179.999).inOrder()
        assertThat(reparsed.route.map { it.latitude }).isEqualTo(hike.route.map { it.latitude })
        assertThat(reparsed.places.single().coordinate).isEqualTo(GeoCoordinate(-16.7505, -180.0))
        assertThat(reparsed.photos.single().coordinate).isEqualTo(GeoCoordinate(-16.751, -180.0))

        val originalLength = RouteGeometry.routeLengthMeters(hike.route)
        assertThat(originalLength).isLessThan(1_000.0)
        assertThat(reparsed.distanceMeters).isWithin(0.1).of(originalLength)

        val originalBounds = LibraryFootprint.fromCoordinates(hike.route.map { it.coordinate })!!
        val reparsedBounds = LibraryFootprint.fromCoordinates(reparsed.route.map { it.coordinate })!!
        assertThat(reparsedBounds.westLon).isWithin(1e-6).of(originalBounds.westLon)
        assertThat(reparsedBounds.lonSpan).isWithin(1e-6).of(originalBounds.lonSpan)
        assertThat(reparsedBounds.lonSpan).isLessThan(0.01)
    }

    @Test
    fun reExportOfImportedFileIsUnchanged() {
        val xml = GpxExporter.exportXml(dateLineHike())
        val reparsed = (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value
        val reimported = dateLineHike().copy(
            route = reparsed.route,
            places = emptyList(),
            photos = emptyList()
        )

        val again = GpxExporter.exportXml(reimported)

        assertThat(trackLongitudes(again)).isEqualTo(trackLongitudes(xml))
    }

    @Test
    fun foreignFileOnPlus180ImportsAndExportsAsMinus180() {
        val foreign = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Other" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="-16.75" lon="180"><name>Pier</name></wpt>
              <trk><name>Ferry</name><trkseg>
                <trkpt lat="-16.7500" lon="179.9990"/>
                <trkpt lat="-16.7502" lon="180"/>
                <trkpt lat="-16.7504" lon="-179.9990"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent()

        val parsed = (GpxParser.parseSingle(foreign.encodeToByteArray()) as GpxParseResult.Success).value
        assertThat(parsed.route.map { it.longitude }).containsExactly(179.999, 180.0, -179.999).inOrder()
        assertThat(parsed.places.single().coordinate.longitude).isEqualTo(180.0)

        val exported = GpxExporter.exportXml(
            dateLineHike().copy(
                route = parsed.route,
                places = listOf(
                    TrailPoint(
                        id = "w-pier",
                        hikeId = HIKE_ID,
                        coordinate = parsed.places.single().coordinate,
                        name = "Pier"
                    )
                ),
                photos = emptyList()
            )
        )

        assertThat(LON_ATTRIBUTE.findAll(exported).map { it.groupValues[1] }.toList())
            .containsExactly("-180.0000000", "179.9990000", "-180.0000000", "-179.9990000").inOrder()
    }

    private fun trackLongitudes(xml: String): List<String> = TRKPT_LON.findAll(xml).map { it.groupValues[1] }.toList()

    private fun dateLineHike(): Hike = Hike(
        id = HIKE_ID,
        title = "Date Line Walk",
        distanceMeters = 0.0,
        dateEpochMillis = 1_767_225_600_000L,
        route = listOf(
            RouteCoordinate(-16.7500, 179.999),
            RouteCoordinate(-16.7502, 180.0),
            RouteCoordinate(-16.7504, 179.99999999),
            RouteCoordinate(-16.7506, 179.99999994),
            RouteCoordinate(-16.7508, -180.0),
            RouteCoordinate(-16.7510, -179.999)
        ),
        places = listOf(
            TrailPoint(
                id = "w-date-line",
                hikeId = HIKE_ID,
                coordinate = GeoCoordinate(-16.7505, 180.0),
                name = "Date Line Hut"
            )
        ),
        photos = listOf(
            HikePhoto(
                id = PHOTO_ID,
                hikeId = HIKE_ID,
                capturedAtEpochMillis = 1_767_225_900_000L,
                coordinate = GeoCoordinate(-16.751, 180.0)
            )
        )
    )

    private companion object {
        val HIKE_ID = HikeId("h-date-line")
        const val PHOTO_ID = "p1"
        val LON_ATTRIBUTE = Regex(" lon=\"([^\"]+)\"")
        val TRKPT_LON = Regex("<trkpt lat=\"[^\"]+\" lon=\"([^\"]+)\"")
    }
}
