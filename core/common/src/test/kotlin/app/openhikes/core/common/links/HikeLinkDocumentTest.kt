package app.openhikes.core.common.links

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeKind
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.toTrailRuns
import app.openhikes.core.testing.SharedHikeFixtures
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class HikeLinkDocumentTest {
    private val start = 1_781_251_200_000L

    private fun source(
        route: List<RouteCoordinate>,
        title: String = "Thumsee Loop",
        places: List<Pair<TrailPoint, String>> = emptyList(),
        tintHex: String = "#1B7F3B",
        zoneId: ZoneId = ZoneOffset.UTC
    ) = HikeLinkSource(
        title = title,
        dateEpochMillis = start,
        zoneId = zoneId,
        recorded = true,
        tintHex = tintHex,
        route = route,
        distanceMeters = 1_234.4,
        places = places,
        untitled = "Hike"
    )

    private fun fieldsOf(source: HikeLinkSource): JsonObject =
        Json.parseToJsonElement(checkNotNull(HikeLinkDocument.of(source)).bytes.decodeToString()).jsonObject

    /** The document as anyone who opens the link reads it, which holds it to every rule of the format. */
    private fun readBack(source: HikeLinkSource): SharedHike {
        val read = SharedHikeDocument.read(checkNotNull(HikeLinkDocument.of(source)).bytes)
        assertThat(read).isInstanceOf(SharedHikeDocumentRead.Read::class.java)
        return (read as SharedHikeDocumentRead.Read).hike
    }

    private fun point(index: Int, elevation: Double? = null, seconds: Long? = null, paused: Boolean = false) =
        RouteCoordinate(
            latitude = 47.7 + index * 1e-4,
            longitude = 12.8,
            elevationMeters = elevation,
            timestampEpochMillis = seconds?.let { start + it * 1_000 },
            boundary = if (paused) RouteBoundary.PAUSED else null
        )

    private fun place(name: String, note: String = "", symbol: String? = null, latitude: Double = 47.7) = TrailPoint(
        id = name,
        hikeId = HikeId("h1"),
        coordinate = GeoCoordinate(latitude, 12.8),
        name = name,
        symbol = symbol,
        note = note
    ) to name

    /** The golden documents are the site's; a line read from one is written as the same text. */
    @Test
    fun aGoldenLineIsWrittenAsTheSiteWritesIt() {
        for (name in listOf(SharedHikeFixtures.THUMSEE_WALK, SharedHikeFixtures.DRAWN_TRAIL)) {
            val golden = SharedHikeFixtures.goldenObject(name)
            val hike = (SharedHikeDocument.read(golden.toString()) as SharedHikeDocumentRead.Read).hike
            val route = hike.route.mapIndexed { index, point ->
                point.copy(timestampEpochMillis = hike.secondsFromStart?.let { start + it[index] * 1_000 })
            }

            val written = fieldsOf(source(route))

            assertThat(written.getValue("line")).isEqualTo(golden.getValue("line"))
            assertThat(written.getValue("kind")).isEqualTo(golden.getValue("kind"))
            assertThat(written.keys).isEqualTo(golden.keys)
            assertThat(
                written.getValue("figures").jsonObject.keys
            ).isEqualTo(golden.getValue("figures").jsonObject.keys)
        }
    }

    @Test
    fun aWalkSendsItsDayAndClockButNoTimeOfDay() {
        val route = listOf(point(0, 500.0, 0), point(1, 512.0, 60), point(2, 505.0, 150))
        val hike = readBack(source(route))

        assertThat(hike.kind).isEqualTo(SharedHikeKind.WALK)
        assertThat(hike.day).isEqualTo(LocalDate.of(2026, 6, 12))
        assertThat(hike.secondsFromStart).containsExactly(0L, 60L, 150L).inOrder()
        assertThat(hike.figures.durationSeconds).isEqualTo(150.0)
        assertThat(hike.figures.distanceMeters).isEqualTo(1_234.0)
        assertThat(hike.figures.estimatedSeconds).isNull()
        assertThat(checkNotNull(HikeLinkDocument.of(source(route))).bytes.decodeToString()).doesNotContain("$start")
    }

    @Test
    fun theDayIsThePhonesOwn() {
        val route = listOf(point(0), point(1))
        assertThat(readBack(source(route, zoneId = ZoneOffset.ofHours(-12))).day).isEqualTo(LocalDate.of(2026, 6, 11))
    }

    @Test
    fun aTrailSendsAWalkingTimeAndNoClock() {
        val hike = readBack(source(listOf(point(0, 500.0), point(1, 540.0), point(2, 510.0))))

        assertThat(hike.kind).isEqualTo(SharedHikeKind.TRAIL)
        assertThat(hike.secondsFromStart).isNull()
        assertThat(hike.figures.durationSeconds).isNull()
        assertThat(hike.figures.estimatedSeconds).isGreaterThan(0.0)
    }

    @Test
    fun aGapInTheHeightsOrTheClockIsFilledByDistance() {
        val route = listOf(point(0, null, 0), point(1, 500.0), point(2, 99_999.0, 100), point(4, 530.0, 90))
        val hike = readBack(source(route.dropLast(1) + point(4, 530.0, 200)))

        assertThat(hike.route.map { it.elevationMeters }).containsExactly(500.0, 500.0, 510.0, 530.0).inOrder()
        assertThat(hike.secondsFromStart).containsExactly(0L, 50L, 100L, 200L).inOrder()
        assertThat(readBack(source(route + point(5, 530.0, 300))).secondsFromStart)
            .containsExactly(0L, 50L, 100L, 100L, 300L).inOrder()
    }

    @Test
    fun aMissingHeightBeforeAPauseAddsNoClimbWhenImported() {
        val route = listOf(point(0, 500.0), point(1, 500.0), point(2), point(3, 800.0, paused = true), point(4, 800.0))
        val hike = readBack(source(route))

        assertThat(hike.route.map { it.elevationMeters }).containsExactly(500.0, 500.0, 500.0, 800.0, 800.0).inOrder()
        assertThat(hike.route[3].isPauseBoundary).isTrue()
        val stats = HikeRouteStatistics.from(checkNotNull(hike.figures.distanceMeters), hike.route)
        assertThat(stats.elevationGainMeters).isEqualTo(0.0)
    }

    @Test
    fun aRunWithoutHeightsCannotBorrowASlopeFromItsNeighbors() {
        val route = listOf(
            point(0, 500.0, 0),
            point(1, paused = true),
            point(2),
            point(3, 800.0, 120, paused = true)
        )
        val hike = readBack(source(route))

        assertThat(hike.route.map { it.elevationMeters }).containsExactly(null, null, null, null)
        assertThat(hike.secondsFromStart).containsExactly(0L, 0L, 120L, 120L).inOrder()
    }

    @Test
    fun nothingTheHikerWasNotAskedForIsSent() {
        val fields = fieldsOf(source(listOf(point(0), point(1))))
        assertThat(fields.getValue("sharedBy")).isEqualTo(JsonNull)
        assertThat(fields.getValue("notes")).isEqualTo(JsonNull)
    }

    @Test
    fun aPauseStaysAPauseEvenWhereItsPointCannotBeDrawn() {
        val offTheMap = point(3, paused = true).copy(latitude = 89.9)
        val hike = readBack(source(listOf(point(0), point(1), offTheMap, point(4), point(5))))

        assertThat(hike.route.map { it.isPauseBoundary }).containsExactly(false, false, true, false).inOrder()
    }

    @Test
    fun aHikeWithoutANameOrAColorStillReads() {
        val hike = readBack(source(listOf(point(0), point(1)), title = "  ", tintHex = "green"))
        assertThat(hike.title).isEqualTo("Hike")
        assertThat(hike.tintHex).isEqualTo("#1B7F3B")
        assertThat(readBack(source(listOf(point(0), point(1)), tintHex = "#d85a17cc")).tintHex).isEqualTo("#D85A17")
    }

    @Test
    fun aLineOfFewerThanTwoPointsIsNoLink() {
        assertThat(HikeLinkDocument.of(source(listOf(point(0))))).isNull()
        assertThat(HikeLinkDocument.of(source(listOf(point(0), point(1).copy(latitude = 89.9))))).isNull()
    }

    @Test
    fun placesGoWithTheirNamesKindsAndNotes() {
        val symbol = TrailPlaceSymbol.entries.first()
        val hike = readBack(
            source(
                listOf(point(0), point(1)),
                places = listOf(
                    place("Hut", note = " Open in summer ", symbol = symbol.rawValue),
                    place("Bench"),
                    place("Nowhere", latitude = 89.9)
                )
            )
        )

        assertThat(hike.places.map { it.name }).containsExactly("Hut", "Bench").inOrder()
        assertThat(hike.places[0].symbol).isEqualTo(symbol)
        assertThat(hike.places[0].note).isEqualTo("Open in summer")
        assertThat(hike.places[1].symbol).isNull()
        assertThat(hike.places[1].note).isNull()
    }

    @Test
    fun tooManyPlacesOrTooLongNotesNeverStopALink() {
        val wordy = List(700) { place("Place $it ${"名".repeat(100)}", note = "語".repeat(1_024)) }
        val hike = readBack(source(listOf(point(0), point(1)), places = wordy))

        assertThat(hike.places.size).isIn(300..500)
        assertThat(hike.places.first().name).startsWith("Place 0 ")
    }

    @Test
    fun theSameHikeIsTheSameDocumentAndAChangedOneIsNot() {
        val route = listOf(point(0, 500.0, 0), point(1, 512.0, 60))
        val digest = HikeLinkDocument.of(source(route))?.digest

        assertThat(HikeLinkDocument.of(source(route))?.digest).isEqualTo(digest)
        assertThat(HikeLinkDocument.of(source(route, title = "Another"))?.digest).isNotEqualTo(digest)
        assertThat(digest).matches("[0-9a-f]{64}")
    }

    @Test
    fun aLongRecordingIsThinnedToFitAndKeepsEveryRunApart() {
        val random = Random(91)
        var latitude = 47.0
        val route = List(200_000) { index ->
            latitude += random.nextDouble(1e-6, 9e-5)
            RouteCoordinate(
                latitude = latitude,
                longitude = 12.0 + random.nextDouble(0.0, 0.01),
                elevationMeters = random.nextDouble(0.0, 3_000.0),
                timestampEpochMillis = start + index * 3_000L,
                boundary = if (index % 2_000 == 1_999) RouteBoundary.PAUSED else null
            )
        }
        val hike = readBack(source(route))

        assertThat(hike.route.size).isGreaterThan(20_000)
        assertThat(hike.route.toTrailRuns().pieces).hasSize(route.toTrailRuns().pieces.size)
        assertThat(hike.route.first().latitude).isWithin(1e-6).of(route.first().latitude)
        assertThat(hike.route.last().latitude).isWithin(1e-6).of(route.last().latitude)
    }

    @Test
    fun thinningPastARunsOnlyHeightKeepsItsElevation() {
        val sample = 75_001
        val route = List(SharedHikeDocument.MAXIMUM_POINTS + 1) { index ->
            val height = when (index) {
                0, 1 -> 500.0
                sample -> 800.0
                else -> null
            }
            point(index, height, paused = index == 2)
        }
        val hike = readBack(source(route))

        assertThat(hike.route.size).isAtMost(SharedHikeDocument.MAXIMUM_POINTS)
        val dropped = SharePolyline.spotOf(route[sample])
        assertThat(hike.route.none { SharePolyline.spotOf(it) == dropped }).isTrue()
        assertThat(hike.route[2].isPauseBoundary).isTrue()
        assertThat(hike.route.take(2).map { it.elevationMeters }).containsExactly(500.0, 500.0)
        assertThat(hike.route.drop(2).all { it.elevationMeters == 800.0 }).isTrue()
    }

    @Test
    fun thinningKeepsTheTurnOfAWalkOutAndBack() {
        val out = List(50) { point(it) }
        val route = out + out.reversed().drop(1)

        assertThat(HikeLinkLine.thinned(route, 5)).contains(point(49))
        assertThat(HikeLinkLine.anchorCount(route)).isEqualTo(3)
    }

    @Test
    fun withTooFewPointsForEveryRunTheLongestKeepTheirs() {
        val short = listOf(point(0), point(1))
        val long = listOf(point(10, paused = true), point(500), point(900))
        val middle = listOf(point(1_000, paused = true), point(1_001))
        val end = listOf(point(1_002, paused = true))

        val thinned = HikeLinkLine.thinned(short + long + middle + end, 4)

        assertThat(thinned.map { it.latitude }).containsExactlyElementsIn(
            listOf(point(0), point(10), point(900), point(1_002)).map { it.latitude }
        ).inOrder()
        assertThat(thinned.map { it.isPauseBoundary }).containsExactly(false, true, false, true).inOrder()
    }

    @Test
    fun numbersAreWrittenAsTheReaderReadsThem() {
        val values = listOf(0L, -1L, 15L, 16L, -16L, 100_000L, -10_000L, 9L)
        assertThat(SharePolyline.decodeIntegers(SharePolyline.encodeIntegers(values), values.size)).isEqualTo(values)
        assertThat(fieldsOf(source(listOf(point(0), point(1)))).getValue("version")).isEqualTo(JsonPrimitive(1))
        assertThat(fieldsOf(source(listOf(point(0), point(1)))).getValue("places").jsonArray).isEmpty()
    }
}
