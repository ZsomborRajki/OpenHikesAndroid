package app.openhikes.core.common.backup

import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.RouteAssembly
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteIndexRange
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class LibraryArchiveSanitizerTest {
    private val limits = LibraryArchiveLimits()

    private fun sanitize(hike: ArchivedHike, limits: LibraryArchiveLimits): ArchivedHike? =
        LibraryArchiveSanitizer.sanitize(hike, limits, EnglishHikeTitleWords)

    @Test
    fun aRecordWithoutATitleTakesTheRestoredHikeTitleItIsGiven() {
        val words = object : HikeTitleWords by EnglishHikeTitleWords {
            override fun restoredHike(): String = "Wiederhergestellte Wanderung"
        }

        val untitled = LibraryArchiveSanitizer.sanitize(baseHike().copy(title = "  "), limits, words)!!
        val titled = LibraryArchiveSanitizer.sanitize(baseHike().copy(title = "Thumsee"), limits, words)!!

        assertThat(untitled.title).isEqualTo("Wiederhergestellte Wanderung")
        assertThat(titled.title).isEqualTo("Thumsee")
    }

    @Test
    fun boundsTextAndFiguresAndFallsBackOnBadStyle() {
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
                ArchivedRoutePoint(47.1, 8.1)
            )
        )

        val sanitized = sanitize(hike, limits)!!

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
    fun keepsABorderNobodyPickedApartFromAPickedBlack() {
        fun bordered(borderHex: String) = baseHike().copy(style = ArchivedRouteStyle(borderHex = borderHex))
        val unpicked = sanitize(bordered(RouteBorder.NONE_HEX), limits)!!
        val pickedBlack = sanitize(bordered(RouteBorder.BLACK_HEX), limits)!!

        assertThat(unpicked.style.borderHex).isEqualTo(RouteBorder.NONE_HEX)
        assertThat(pickedBlack.style.borderHex).isEqualTo(RouteBorder.BLACK_HEX)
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

        assertThat(sanitize(baseHike().copy(id = "../evil"), limits)).isNull()
        assertThat(sanitize(baseHike().copy(id = ".."), limits)).isNull()
        assertThat(sanitize(baseHike().copy(rawRoute = List(3) { point }), small)).isNull()
        assertThat(sanitize(baseHike().copy(places = List(2) { place }), small)).isNull()
        assertThat(sanitize(baseHike().copy(walks = List(2) { walk }), small)).isNull()
        assertThat(sanitize(baseHike().copy(photos = List(2) { photo }), small)).isNull()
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
            sanitize(baseHike().copy(pendingCommunityPhotos = List(2) { pending }), small)
        ).isNull()
        assertThat(sanitize(baseHike(), small)).isNotNull()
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

        val sanitized = sanitize(hike, limits)!!

        assertThat(sanitized.places.map { it.id }).containsExactly("hut")
        assertThat(sanitized.places.single().osm).isNull()
        val (a, b, c) = sanitized.photos
        assertThat(a.pathExtension).isEqualTo("jpeg")
        assertThat(a.latitude).isNull()
        assertThat(a.matchEvidence).isNull()
        assertThat(a.placeId).isEqualTo("hut")
        assertThat(a.license).isEqualTo(HikePhotoLicense(name = "CC BY", sourceUrl = ""))
        assertThat(a.file).isNull()
        assertThat(b.placeId).isNull()
        assertThat(b.file).isNull()
        assertThat(c.placeId).isNull()
        assertThat(c.file).isEqualTo("photos/3.png")
    }

    @Test
    fun onlyWebPagesReturnAsLinksAndThePhotoKeepsItsCredit() {
        val credit = HikePhotoLicense(
            name = "CC BY",
            sourceUrl = "https://example.org/photo",
            url = "http://example.org/"
        )
        val photo = ArchivedPhoto(
            id = "a",
            capturedAtEpochMillis = 0L,
            importedAuthorName = "Clara",
            license = credit,
            file = "photos/1.jpeg"
        )
        val hike = baseHike().copy(
            photos = listOf(
                photo.copy(license = credit.copy(sourceUrl = "tel:123")),
                photo.copy(id = "b", license = credit.copy(url = "intent://example.org")),
                photo.copy(id = "c", license = credit.copy(sourceUrl = "HTTPS://example.org/photo"))
            )
        )

        val (a, b, c) = sanitize(hike, limits)!!.photos

        assertThat(a.license).isEqualTo(credit.copy(sourceUrl = ""))
        assertThat(a.importedAuthorName).isEqualTo("Clara")
        assertThat(a.file).isEqualTo(photo.file)
        assertThat(b.license).isEqualTo(credit.copy(url = null))
        assertThat(c.license).isEqualTo(credit)
    }

    @Test
    fun aPhotoKeepsTheExtensionOfEachFormatThePhotoStoreHolds() {
        for (extension in listOf("jpeg", "png", "webp", "heic", "avif", "gif", "bmp", "dng")) {
            val photo = ArchivedPhoto(id = "a", capturedAtEpochMillis = 0L, pathExtension = extension)

            assertThat(sanitize(baseHike().copy(photos = listOf(photo)), limits)!!.photos.single().pathExtension)
                .isEqualTo(extension)
        }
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

        val sanitized = sanitize(baseHike().copy(walks = listOf(walk)), limits)!!.walks.single()

        assertThat(sanitized.distanceMeters).isEqualTo(0.0)
        assertThat(sanitized.durationSeconds).isEqualTo(5.0)
        assertThat(sanitized.coveredIntervals).containsExactly(0.0, 4.0).inOrder()
        assertThat(sanitized.endReason).isEqualTo("ended")
    }

    @Test
    fun refusesAHikeWhoseRouteLineHoldsAPointOffTheGlobe() {
        val intact = listOf(
            ArchivedRoutePoint(0.0, 0.0),
            ArchivedRoutePoint(0.0001, 0.0),
            ArchivedRoutePoint(0.0100, 0.0, boundary = RouteBoundary.PAUSED),
            ArchivedRoutePoint(0.0101, 0.0),
            ArchivedRoutePoint(0.0102, 0.0)
        )
        val damaged = intact.mapIndexed { index, point -> if (index == 2) point.copy(latitude = 91.0) else point }
        val hike = baseHike().copy(distanceMeters = 33.36, route = intact, originalRoute = intact, rawRoute = intact)

        val kept = sanitize(hike, limits)!!
        assertThat(kept.route.map { it.boundary }).containsExactly(null, null, RouteBoundary.PAUSED, null, null)
            .inOrder()
        assertThat(kept.distanceMeters).isEqualTo(33.36)

        // Dropping the paused point would turn the transfer into a walked leg (33.36 m → 1,134 m).
        assertThat(sanitize(hike.copy(route = damaged), limits)).isNull()
        assertThat(sanitize(hike.copy(originalRoute = damaged), limits)).isNull()
        assertThat(sanitize(hike.copy(rawRoute = damaged), limits)).isNull()
        val notANumber = intact.mapIndexed { index, point ->
            if (index == 4) point.copy(longitude = Double.NaN) else point
        }
        assertThat(sanitize(hike.copy(route = notANumber), limits)).isNull()
    }

    @Test
    fun dropsRouteEditWhoseAssemblyIndicesDoNotFitStoredRoutes() {
        val outOfBoundsEdit = RouteEdit(
            assembly = RouteAssembly(
                pieces = listOf(RouteAssembly.Piece.Kept(RouteIndexRange(0, 10))),
                checks = emptyList()
            )
        )
        val sanitized = sanitize(
            baseHike().copy(routeEdit = LibraryArchiveCodec.encodeRouteEdit(outOfBoundsEdit)),
            limits
        )!!

        assertThat(sanitized.routeEdit).isNull()
    }

    @Test
    fun keepsCheckRouteStateOfARecordingThatNeverKeptATraceAndDropsOneWhoseTraceIsLost() {
        fun hike(savedChoice: RouteCheck.Choice, rawPointCount: Int?) = baseHike().copy(
            routeEdit = LibraryArchiveCodec.encodeRouteEdit(
                RouteEdit(
                    assembly = RouteAssembly(
                        pieces = listOf(RouteAssembly.Piece.Check(0)),
                        checks = listOf(
                            RouteCheck(
                                id = 0,
                                kind = RouteCheck.Kind.GAP,
                                savedChoice = savedChoice,
                                savedRange = RouteIndexRange(0, 1),
                                rawRange = RouteIndexRange(0, 1)
                            )
                        )
                    )
                )
            ),
            rawRoutePointCount = rawPointCount
        )
        fun keepsEdit(hike: ArchivedHike) = sanitize(hike, limits)!!.routeEdit != null

        assertThat(keepsEdit(hike(RouteCheck.Choice.Gps, rawPointCount = 0))).isTrue()
        assertThat(keepsEdit(hike(RouteCheck.Choice.Matched, rawPointCount = 0))).isTrue()
        // A backup from before the count was written: a stretch saved on the trail had a trace.
        assertThat(keepsEdit(hike(RouteCheck.Choice.Gps, rawPointCount = null))).isTrue()
        assertThat(keepsEdit(hike(RouteCheck.Choice.Matched, rawPointCount = null))).isFalse()
    }

    @Test
    fun rejectsAHikeWhoseRawTraceIsNotThePointsItCounts() {
        val trace = listOf(ArchivedRoutePoint(47.0, 8.0), ArchivedRoutePoint(47.1, 8.1))
        fun sanitized(points: List<ArchivedRoutePoint>, count: Int?) =
            sanitize(baseHike().copy(rawRoute = points, rawRoutePointCount = count), limits)

        assertThat(sanitized(emptyList(), count = 2)).isNull()
        assertThat(sanitized(trace.take(1), count = 2)).isNull()
        assertThat(sanitized(trace, count = 0)).isNull()
        assertThat(sanitized(trace, count = 2)?.rawRoute).isEqualTo(trace)
        assertThat(sanitized(trace, count = null)?.rawRoute).isEqualTo(trace)
        assertThat(sanitized(emptyList(), count = 0)).isNotNull()
    }

    private fun baseHike() = ArchivedHike(
        id = "hike-1",
        title = "Ridge",
        distanceMeters = 1_000.0,
        dateEpochMillis = 0L,
        route = listOf(ArchivedRoutePoint(47.0, 8.0), ArchivedRoutePoint(47.1, 8.1))
    )
}
