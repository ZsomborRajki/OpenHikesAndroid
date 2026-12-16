package app.openhikes.core.common.backup

import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailPlaceOsm
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class LibraryArchiveSanitizerTest {
    private val limits = LibraryArchiveLimits()

    @Test
    fun boundsTextDropsOffGlobePointsAndFallsBackOnBadStyle() {
        val longTitle = "🏔️".repeat(200)
        val hike = baseHike().copy(
            title = longTitle,
            customName = "   ",
            distanceMeters = Double.NaN,
            durationSeconds = -1.0,
            style = ArchivedRouteStyle(tintHex = "red", borderHex = "#12", widthDp = 99.0, linePattern = "zigzag"),
            keywords = "k".repeat(1_000),
            routeEdit = JsonPrimitive("not an edit"),
            surfaceMetersByCategory = mapOf("paved" to 10.0, "gravel" to Double.POSITIVE_INFINITY, "" to 3.0),
            route = listOf(
                ArchivedRoutePoint(47.0, 8.0, elevationMeters = Double.NaN),
                ArchivedRoutePoint(91.0, 8.0),
                ArchivedRoutePoint(47.0, Double.NaN),
                ArchivedRoutePoint(47.1, 8.1)
            )
        )

        val sanitized = LibraryArchiveSanitizer.sanitize(hike, limits)!!

        assertThat(sanitized.title.codePointCount(0, sanitized.title.length)).isAtMost(512)
        assertThat(sanitized.title.toByteArray().size).isAtMost(512)
        assertThat(sanitized.customName).isNull()
        assertThat(sanitized.distanceMeters).isEqualTo(0.0)
        assertThat(sanitized.durationSeconds).isNull()
        assertThat(sanitized.style.tintHex).isEqualTo(RouteTint.DEFAULT_HEX)
        assertThat(sanitized.style.borderHex).isEqualTo(RouteBorder.NONE_HEX)
        assertThat(sanitized.style.widthDp).isEqualTo(12.0)
        assertThat(sanitized.style.linePattern).isEqualTo("directional")
        assertThat(sanitized.keywords!!.length).isEqualTo(256)
        assertThat(sanitized.routeEdit).isNull()
        assertThat(sanitized.surfaceMetersByCategory).containsExactly("paved", 10.0)
        assertThat(sanitized.route.map { it.latitude }).containsExactly(47.0, 47.1).inOrder()
        assertThat(sanitized.route.first().elevationMeters).isNull()
    }

    @Test
    fun refusesUnsafeIdsAndHikesCarryingMoreThanTheLimits() {
        val point = ArchivedRoutePoint(47.0, 8.0)
        val place = ArchivedPlace(id = "p", latitude = 47.0, longitude = 8.0)
        val small =
            LibraryArchiveLimits(maxRoutePoints = 2, maxPlacesPerHike = 1, maxWalksPerHike = 1, maxPhotosPerHike = 1)
        val walk =
            ArchivedWalk(
                id = "w",
                startedAtEpochMillis = 0L,
                endedAtEpochMillis = 1L,
                distanceMeters = 1.0,
                durationSeconds = 1.0
            )
        val photo = ArchivedPhoto(id = "f", capturedAtEpochMillis = 0L)

        assertThat(LibraryArchiveSanitizer.sanitize(baseHike().copy(id = "../evil"), limits)).isNull()
        assertThat(LibraryArchiveSanitizer.sanitize(baseHike().copy(id = ".."), limits)).isNull()
        assertThat(LibraryArchiveSanitizer.sanitize(baseHike().copy(rawRoute = List(3) { point }), small)).isNull()
        assertThat(LibraryArchiveSanitizer.sanitize(baseHike().copy(places = List(2) { place }), small)).isNull()
        assertThat(LibraryArchiveSanitizer.sanitize(baseHike().copy(walks = List(2) { walk }), small)).isNull()
        assertThat(LibraryArchiveSanitizer.sanitize(baseHike().copy(photos = List(2) { photo }), small)).isNull()
        val pending = ArchivedPendingCommunityPhoto(
            commonsId = "M1",
            pageId = 1,
            latitude = 47.0,
            longitude = 8.0,
            capturedAtEpochMillis = 0L,
            thumbnailUrl = "https://example.org/1.jpg",
            creditJson = "{}"
        )
        assertThat(
            LibraryArchiveSanitizer.sanitize(baseHike().copy(pendingCommunityPhotos = List(2) { pending }), small)
        ).isNull()
        assertThat(LibraryArchiveSanitizer.sanitize(baseHike(), small)).isNotNull()
    }

    @Test
    fun keepsPhotosFiledOnlyUnderTheirOwnHikesPlacesAndSanitizesFilesAndCredits() {
        val hike = baseHike().copy(
            places = listOf(
                ArchivedPlace(
                    id = "hut",
                    latitude = 47.0,
                    longitude = 8.0,
                    osm = LibraryArchiveCodec.encodeOsm(TrailPlaceOsm("bogus", 1L))
                ),
                ArchivedPlace(id = "sea", latitude = 100.0, longitude = 8.0)
            ),
            photos = listOf(
                ArchivedPhoto(
                    id = "a",
                    capturedAtEpochMillis = 0L,
                    pathExtension = "EXE",
                    latitude = 47.0,
                    longitude = null,
                    matchEvidence = "telepathy",
                    placeId = "hut",
                    license = HikePhotoLicense(name = "CC BY", sourceUrl = " "),
                    file = "photos/../../x.jpeg"
                ),
                ArchivedPhoto(
                    id = "b",
                    capturedAtEpochMillis = 0L,
                    placeId = "sea",
                    isPlaceOnly = true,
                    file = "photos/2.jpeg"
                ),
                ArchivedPhoto(id = "c", capturedAtEpochMillis = 0L, placeId = "elsewhere", file = "photos/./3.png")
            )
        )

        val sanitized = LibraryArchiveSanitizer.sanitize(hike, limits)!!

        assertThat(sanitized.places.map { it.id }).containsExactly("hut")
        assertThat(sanitized.places.single().osm).isNull()
        val (a, b, c) = sanitized.photos
        assertThat(a.pathExtension).isEqualTo("jpeg")
        assertThat(a.latitude).isNull()
        assertThat(a.matchEvidence).isNull()
        assertThat(a.placeId).isEqualTo("hut")
        assertThat(a.license).isNull()
        assertThat(a.file).isNull()
        assertThat(b.placeId).isNull()
        assertThat(b.file).isNull()
        assertThat(c.placeId).isNull()
        assertThat(c.file).isEqualTo("photos/3.png")
    }

    @Test
    fun keepsWalksWithFiniteFiguresAndAKnownEndReason() {
        val walk = ArchivedWalk(
            id = "w",
            startedAtEpochMillis = 0L,
            endedAtEpochMillis = 1L,
            distanceMeters = Double.NaN,
            durationSeconds = 5.0,
            coveredIntervals = listOf(0.0, Double.NaN, 4.0),
            endReason = "eaten-by-bear"
        )

        val sanitized = LibraryArchiveSanitizer.sanitize(baseHike().copy(walks = listOf(walk)), limits)!!.walks.single()

        assertThat(sanitized.distanceMeters).isEqualTo(0.0)
        assertThat(sanitized.durationSeconds).isEqualTo(5.0)
        assertThat(sanitized.coveredIntervals).containsExactly(0.0, 4.0).inOrder()
        assertThat(sanitized.endReason).isEqualTo("ended")
    }

    private fun baseHike() = ArchivedHike(
        id = "hike-1",
        title = "Ridge",
        distanceMeters = 1_000.0,
        dateEpochMillis = 0L,
        route = listOf(ArchivedRoutePoint(47.0, 8.0), ArchivedRoutePoint(47.1, 8.1))
    )
}
