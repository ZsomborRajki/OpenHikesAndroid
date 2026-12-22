package app.openhikes.core.common.backup

import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteMotion
import app.openhikes.core.model.RouteProvenance
import app.openhikes.core.model.TrailPlaceFact
import app.openhikes.core.model.TrailPlaceOsm
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

class LibraryArchiveCodecTest {
    private val route = listOf(
        ArchivedRoutePoint.from(RouteCoordinate(47.0, 8.0, 500.0, 1_780_000_000_000L)),
        ArchivedRoutePoint.from(
            RouteCoordinate(
                latitude = 47.001,
                longitude = 8.001,
                elevationMeters = Double.NaN,
                motion = RouteMotion.NON_PEDESTRIAN,
                provenance = RouteProvenance.INFERRED,
                boundary = RouteBoundary.PAUSED
            )
        )
    )

    private val places = listOf(
        ArchivedPlace(
            id = "place-1",
            latitude = 47.0,
            longitude = 8.0,
            name = "Hut",
            osm = LibraryArchiveCodec.encodeOsm(
                TrailPlaceOsm("node", 42L, listOf(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "2100")), "Q1")
            )
        )
    )

    private val walks = listOf(
        ArchivedWalk(
            id = "walk-1",
            startedAtEpochMillis = 1L,
            endedAtEpochMillis = 2L,
            distanceMeters = 3.0,
            durationSeconds = 4.0,
            coveredIntervals = listOf(0.0, 3.0),
            endReason = "reachedEnd",
            routeRevision = "rev"
        )
    )

    private val photos = listOf(
        ArchivedPhoto(
            id = "photo-1",
            capturedAtEpochMillis = 7L,
            pathExtension = "png",
            latitude = 47.0,
            longitude = 8.0,
            matchEvidence = "time",
            importedAuthorName = "Ann",
            license = HikePhotoLicense(name = "CC BY 4.0", sourceUrl = "https://commons.wikimedia.org/x"),
            placeId = "place-1",
            file = "photos/1.png"
        )
    )

    @Test
    fun hikeRecordRoundTripsEveryPortableFieldAndLeavesTheStreamOpen() {
        val hike = fullyPopulatedHike()
        val out = ByteArrayOutputStream()

        LibraryArchiveCodec.encodeHike(hike, out)
        out.write('\n'.code)

        val decoded = LibraryArchiveCodec.decodeHike(ByteArrayInputStream(out.toByteArray()))
        assertThat(decoded).isEqualTo(hike)
        assertThat(decoded!!.route[1].elevationMeters).isNull()
        assertThat(decoded.routeEdit?.let(LibraryArchiveCodec::decodeRouteEdit)?.trimRange).isEqualTo(10.0..900.0)
        assertThat(decoded.places.single().osm?.let(LibraryArchiveCodec::decodeOsm)?.wikidata).isEqualTo("Q1")
    }

    @Test
    fun ignoresUnknownKeysAndRejectsRecordsThatAreNotHikes() {
        val withExtras = """
            {"id":"a","title":"A","distanceMeters":1.0,"dateEpochMillis":2,"futureField":[1,2],
             "route":[{"lat":1.0,"lon":2.0,"motion":"TELEPORTED"}]}
        """.trimIndent()

        val decoded = LibraryArchiveCodec.decodeHike(ByteArrayInputStream(withExtras.toByteArray()))

        assertThat(decoded?.id).isEqualTo("a")
        assertThat(decoded?.commonsPhotosAsked).isFalse()
        assertThat(decoded?.rawRoutePointCount).isNull()
        assertThat(decoded?.route?.single()?.motion).isNull()
        assertThat(LibraryArchiveCodec.decodeHike(ByteArrayInputStream("[]".toByteArray()))).isNull()
        assertThat(LibraryArchiveCodec.decodeHike(ByteArrayInputStream("{\"id\":".toByteArray()))).isNull()
        assertThat(LibraryArchiveCodec.decodeManifest("nope".toByteArray())).isNull()
        assertThat(LibraryArchiveCodec.decodeRouteEdit(JsonPrimitive("x"))).isNull()
        assertThat(LibraryArchiveCodec.decodeOsm(buildJsonObject { put("elementType", "node") })).isNull()
    }

    private fun fullyPopulatedHike() = ArchivedHike(
        id = "hike-1",
        title = "Ridge Loop",
        customName = "Sunday ridge",
        distanceMeters = 12_345.6,
        durationSeconds = 9_000.0,
        dateEpochMillis = 1_780_000_000_000L,
        style = ArchivedRouteStyle(
            tintHex = "#D85A17",
            borderHex = "#FFFFFFFF",
            widthDp = 5.0,
            linePattern = "dashed"
        ),
        autoFollowEnabled = false,
        trackDescription = "Up and over",
        author = "Hiker",
        keywords = "ridge",
        importedFromListingId = "listing-9",
        commonsPhotosAsked = true,
        routeEdit = LibraryArchiveCodec.encodeRouteEdit(RouteEdit(trimStartMeters = 10.0, trimEndMeters = 900.0)),
        surfaceMetersByCategory = mapOf("paved" to 120.0),
        difficultyMetersByGrade = mapOf("T2" to 800.0),
        originalRoute = listOf(ArchivedRoutePoint(46.9, 7.9)),
        rawRoute = listOf(ArchivedRoutePoint(46.8, 7.8, timestampEpochMillis = 5L)),
        rawRoutePointCount = 1,
        route = route,
        places = places,
        walks = walks,
        photos = photos
    )
}
