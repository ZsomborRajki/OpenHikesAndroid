package app.openhikes.core.common.links

import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeKind
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.toTrailRuns
import app.openhikes.core.testing.SharedHikeFixtures
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class SharedHikeDocumentTest {
    private val walk = SharedHikeFixtures.goldenObject(SharedHikeFixtures.THUMSEE_WALK)
    private val trail = SharedHikeFixtures.goldenObject(SharedHikeFixtures.DRAWN_TRAIL)

    private fun read(text: String): SharedHikeDocumentRead = SharedHikeDocument.read(text)

    private fun hike(text: String): SharedHike {
        val read = read(text)
        assertThat(read).isInstanceOf(SharedHikeDocumentRead.Read::class.java)
        return (read as SharedHikeDocumentRead.Read).hike
    }

    private fun assertRefused(text: String, reasonPart: String) {
        val read = read(text)
        assertThat(read).isInstanceOf(SharedHikeDocumentRead.Refused::class.java)
        assertThat((read as SharedHikeDocumentRead.Refused).reason).contains(reasonPart)
    }

    private fun withTop(key: String, value: JsonElement, document: JsonObject = walk) =
        SharedHikeFixtures.replacing(document, key, value)

    private fun withLine(key: String, value: JsonElement, document: JsonObject = walk) =
        SharedHikeFixtures.replacing(document, key, value, inside = "line")

    private fun withFigure(key: String, value: JsonElement) =
        SharedHikeFixtures.replacing(walk, key, value, inside = "figures")

    private fun withPlace(key: String, value: JsonElement): String {
        val place = walk.getValue("places").jsonArray[0].jsonObject
        return withTop("places", JsonArray(listOf(JsonObject(place + (key to value)))))
    }

    // The golden documents

    @Test
    fun goldenWalkReadsEveryField() {
        val hike = hike(SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK))

        assertThat(hike.title).isEqualTo("Thumsee Loop")
        assertThat(hike.day).isEqualTo(LocalDate.of(2026, 6, 12))
        assertThat(hike.kind).isEqualTo(SharedHikeKind.WALK)
        assertThat(hike.recorded).isTrue()
        assertThat(hike.sharedBy).isEqualTo("Anna")
        assertThat(hike.notes).startsWith("Clear water")
        assertThat(hike.tintHex).isEqualTo("#1B7F3B")
        assertThat(hike.route).hasSize(49)
        assertThat(hike.route.first().latitude).isWithin(1e-9).of(47.7165)
        assertThat(hike.route.first().elevationMeters).isWithin(1e-9).of(528.0)
        assertThat(hike.route.all { it.timestampEpochMillis == null }).isTrue()
        assertThat(hike.secondsFromStart).hasSize(49)
        assertThat(hike.secondsFromStart!!.first()).isEqualTo(0L)
        assertThat(hike.secondsFromStart!!.last()).isEqualTo(7800L)
        assertThat(hike.figures.distanceMeters).isEqualTo(5257.0)
        assertThat(hike.figures.durationSeconds).isEqualTo(7800.0)
        assertThat(hike.figures.movingSeconds).isEqualTo(7200.0)
        assertThat(hike.figures.estimatedSeconds).isNull()
        assertThat(hike.places.map { it.name }).containsExactly("Bench", "Parking by the Lake").inOrder()
        assertThat(hike.places.map { it.symbol })
            .containsExactly(TrailPlaceSymbol.VIEWPOINT, TrailPlaceSymbol.PARKING).inOrder()
        assertThat(hike.places.map { it.note }).containsExactly(null, "Free before nine.").inOrder()
    }

    @Test
    fun goldenWalkKeepsItsPauseABreakThatIsNeverJoined() {
        val hike = hike(SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK))

        assertThat(hike.route.indices.filter { hike.route[it].boundary == RouteBoundary.PAUSED }).containsExactly(25)
        val runs = hike.route.toTrailRuns().walkedRuns
        assertThat(runs).containsExactly(0..24, 25..48).inOrder()
        val walked = runs.sumOf { RouteGeometry.routeLengthMeters(hike.route.subList(it.first, it.last + 1)) }
        val bridge = RouteGeometry.distanceMeters(hike.route[24].coordinate, hike.route[25].coordinate)
        assertThat(bridge).isGreaterThan(1.0)
        assertThat(RouteGeometry.routeLengthMeters(hike.route)).isWithin(1e-6).of(walked)
    }

    @Test
    fun goldenWalkIsDatedNoonOfItsDayAndMakesUpNoTimeOfDay() {
        val hike = hike(SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK))
        val berlin = ZoneId.of("Europe/Berlin")

        assertThat(hike.savedDateEpochMillis(berlin))
            .isEqualTo(LocalDate.of(2026, 6, 12).atTime(12, 0).atZone(berlin).toInstant().toEpochMilli())
        assertThat(hike.route.all { it.timestampEpochMillis == null }).isTrue()
    }

    @Test
    fun goldenTrailHasNoClockAndOneShelter() {
        val hike = hike(SharedHikeFixtures.goldenText(SharedHikeFixtures.DRAWN_TRAIL))

        assertThat(hike.title).isEqualTo("Up to the Kühroint Hut")
        assertThat(hike.kind).isEqualTo(SharedHikeKind.TRAIL)
        assertThat(hike.recorded).isFalse()
        assertThat(hike.sharedBy).isNull()
        assertThat(hike.notes).isNull()
        assertThat(hike.secondsFromStart).isNull()
        assertThat(hike.route.none { it.boundary != null }).isTrue()
        assertThat(hike.route.all { it.elevationMeters != null }).isTrue()
        assertThat(hike.figures.estimatedSeconds).isEqualTo(8580.0)
        assertThat(hike.places.single().symbol).isEqualTo(TrailPlaceSymbol.SHELTER)
    }

    @Test
    fun goldenBytesReadAsTheirText() {
        val read = SharedHikeDocument.read(SharedHikeFixtures.goldenBytes(SharedHikeFixtures.DRAWN_TRAIL))
        assertThat(read).isEqualTo(read(SharedHikeFixtures.goldenText(SharedHikeFixtures.DRAWN_TRAIL)))
    }

    @Test
    fun unknownKeysAreIgnored() {
        assertThat(hike(withTop("comingLater", JsonPrimitive("anything"))).title).isEqualTo("Thumsee Loop")
    }

    // Format and version

    @Test
    fun anotherFormatIsRefused() {
        assertRefused(withTop("format", JsonPrimitive("openhikes.other")), "document.format")
    }

    @Test
    fun aLaterVersionIsANewerDocument() {
        assertThat(read(withTop("version", JsonPrimitive(2)))).isEqualTo(SharedHikeDocumentRead.NewerVersion)
    }

    @Test
    fun aVersionThisReaderDoesNotKnowIsRefused() {
        assertRefused(withTop("version", JsonPrimitive(0)), "document.version")
        assertRefused(withTop("version", JsonPrimitive("1")), "document.version")
        assertRefused(SharedHikeFixtures.removing(walk, "version"), "document.version")
    }

    @Test
    fun whatIsNoJsonObjectIsRefused() {
        assertRefused("not json", "not JSON")
        assertRefused("[]", "document is not an object")
        assertRefused("", "not JSON")
    }

    @Test
    fun aDocumentOver512KibIsRefusedBeforeItIsParsed() {
        val padding = " ".repeat(SharedHikeDocument.MAXIMUM_BYTES)
        assertRefused(SharedHikeFixtures.goldenText(SharedHikeFixtures.DRAWN_TRAIL) + padding, "larger than 512 KiB")
        val multibyte = withTop("comingLater", JsonPrimitive("山".repeat(SharedHikeDocument.MAXIMUM_BYTES / 3)))
        assertThat(multibyte.length).isLessThan(SharedHikeDocument.MAXIMUM_BYTES)
        assertRefused(multibyte, "larger than 512 KiB")
    }

    @Test
    fun bytesThatAreNotUtf8AreRefused() {
        val read = SharedHikeDocument.read(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D))
        assertThat(read).isEqualTo(SharedHikeDocumentRead.Refused("document is not UTF-8"))
    }

    // Texts

    @Test
    fun aMissingKeyIsRefusedEvenWhereNullIsAllowed() {
        assertRefused(SharedHikeFixtures.removing(walk, "sharedBy"), "document.sharedBy is missing")
        assertRefused(SharedHikeFixtures.removing(walk, "seconds", inside = "line"), "document.line.seconds is missing")
        assertRefused(SharedHikeFixtures.removing(walk, "movingSeconds", inside = "figures"), "is missing")
    }

    @Test
    fun aTitleIsTrimmedAsTheAppTrimsAndCountedInCharacters() {
        assertThat(hike(withTop("title", JsonPrimitive("  Ridge \n"))).title).isEqualTo("Ridge")
        assertRefused(withTop("title", JsonPrimitive("    ")), "document.title")
        assertRefused(withTop("title", JsonPrimitive("a".repeat(129))), "document.title")
        // 128 flags are 128 characters but 1,024 bytes: read, then kept on whole flags within 512 bytes.
        val flags = hike(withTop("title", JsonPrimitive("🇦🇹".repeat(128)))).title
        assertThat(flags).isEqualTo("🇦🇹".repeat(64))
        assertRefused(withTop("title", JsonPrimitive(12)), "document.title is not a string")
    }

    @Test
    fun aNameAndNotesOutsideTheirLengthsAreRefused() {
        assertRefused(withTop("sharedBy", JsonPrimitive("x".repeat(65))), "document.sharedBy")
        assertRefused(withTop("sharedBy", JsonPrimitive(" ")), "document.sharedBy")
        assertRefused(withTop("notes", JsonPrimitive("x".repeat(4097))), "document.notes")
        assertThat(hike(withTop("notes", JsonPrimitive("x".repeat(4096)))).notes).hasLength(4096)
    }

    @Test
    fun aDayMustBeOnTheCalendar() {
        assertRefused(withTop("date", JsonPrimitive("2026-02-30")), "not a day of the calendar")
        assertRefused(withTop("date", JsonPrimitive("2026-6-12")), "is not YYYY-MM-DD")
        assertRefused(withTop("date", JsonPrimitive("2026-06-12T10:00")), "is not YYYY-MM-DD")
        assertThat(hike(withTop("date", JsonPrimitive("2028-02-29"))).day).isEqualTo(LocalDate.of(2028, 2, 29))
    }

    @Test
    fun aTintMustBeSixHexDigitsAndReadsInCapitals() {
        assertThat(hike(withTop("tint", JsonPrimitive("#c2410c"))).tintHex).isEqualTo("#C2410C")
        assertRefused(withTop("tint", JsonPrimitive("#c2410cff")), "document.tint")
        assertRefused(withTop("tint", JsonPrimitive("green")), "document.tint")
    }

    @Test
    fun aKindAndRecordedFlagMustBeWhatTheFormatSays() {
        assertRefused(withTop("kind", JsonPrimitive("run")), "document.kind")
        assertRefused(withTop("recorded", JsonPrimitive("true")), "document.recorded")
    }

    // The line

    @Test
    fun aTrailWithAClockIsRefused() {
        val seconds = SharedHikeFixtures.encodeIntegers(List(8) { it.toLong() })
        assertRefused(withLine("seconds", JsonPrimitive(seconds), trail), "is set on a trail")
    }

    @Test
    fun aLineOfFewerThanTwoPointsIsRefused() {
        val one = SharedHikeFixtures.encodeCoordinates(listOf(47.0 to 12.0))
        val line = JsonObject(
            mapOf(
                "points" to JsonPrimitive(one),
                "elevations" to JsonNull,
                "seconds" to JsonNull,
                "breaks" to JsonArray(emptyList())
            )
        )
        assertRefused(withTop("line", line, trail), "fewer than two points")
    }

    @Test
    fun aPointOffTheGlobeIsRefused() {
        val points = SharedHikeFixtures.encodeCoordinates(listOf(47.0 to 12.0, 91.0 to 12.0))
        val line = JsonObject(
            mapOf(
                "points" to JsonPrimitive(points),
                "elevations" to JsonNull,
                "seconds" to JsonNull,
                "breaks" to JsonArray(emptyList())
            )
        )
        assertRefused(withTop("line", line, trail), "off the globe")
    }

    @Test
    fun aPolylineWithACharacterNoEncoderWritesOrCutShortIsRefused() {
        val points = walk.getValue("line").jsonObject.getValue("points").toString().trim('"')
        assertRefused(withLine("points", JsonPrimitive(points + "é")), "is not a polyline")
        assertRefused(withLine("points", JsonPrimitive(points.dropLast(1) + "_")), "is not a polyline")
    }

    @Test
    fun aLineOfMoreThan150000PointsIsRefused() {
        // '?' is a zero difference: 150,001 points of two characters each, well inside 512 KiB.
        val points = "??".repeat(SharedHikeDocument.MAXIMUM_POINTS + 1)
        val line = JsonObject(
            mapOf(
                "points" to JsonPrimitive(points),
                "elevations" to JsonNull,
                "seconds" to JsonNull,
                "breaks" to JsonArray(emptyList())
            )
        )
        assertRefused(withTop("line", line, trail), "more than 150000 points")
    }

    @Test
    fun aStreamMustHoldOneValuePerPoint() {
        val heights = SharedHikeFixtures.encodeIntegers(List(48) { 5_000L })
        assertRefused(withLine("elevations", JsonPrimitive(heights)), "document.line.elevations is shorter")
        val tooMany = SharedHikeFixtures.encodeIntegers(List(50) { 5_000L })
        assertRefused(withLine("elevations", JsonPrimitive(tooMany)), "longer than the line")
    }

    @Test
    fun aHeightNoPlaceOnEarthHasIsRefused() {
        val heights = SharedHikeFixtures.encodeIntegers(List(49) { if (it == 3) 100_001L else 5_000L })
        assertRefused(withLine("elevations", JsonPrimitive(heights)), "a height no place on Earth has")
    }

    @Test
    fun aClockThatRunsBackwardsOrStartsBeforeZeroIsRefused() {
        val backwards = SharedHikeFixtures.encodeIntegers(List(49) { if (it == 10) 5L else it * 60L })
        assertRefused(withLine("seconds", JsonPrimitive(backwards)), "runs backwards")
        val early = SharedHikeFixtures.encodeIntegers(List(49) { it * 60L - 1 })
        assertRefused(withLine("seconds", JsonPrimitive(early)), "runs backwards")
    }

    @Test
    fun breaksMustBeAscendingWholePointIndexesAfterTheFirst() {
        fun breaks(vararg values: JsonElement) = withLine("breaks", JsonArray(values.toList()))
        assertRefused(breaks(JsonPrimitive(0)), "not ascending")
        assertRefused(breaks(JsonPrimitive(49)), "not ascending")
        assertRefused(breaks(JsonPrimitive(25), JsonPrimitive(25)), "not ascending")
        assertRefused(breaks(JsonPrimitive(30), JsonPrimitive(25)), "not ascending")
        assertRefused(breaks(JsonPrimitive(25.5)), "not a whole number")
        assertRefused(breaks(JsonPrimitive("25")), "not a whole number")
        val read = hike(breaks(JsonPrimitive(10), JsonPrimitive(25)))
        assertThat(read.route.toTrailRuns().walkedRuns).containsExactly(0..9, 10..24, 25..48).inOrder()
    }

    // Numbers

    @Test
    fun aBrokenNumberIsRefused() {
        assertRefused(withFigure("distanceMeters", JsonPrimitive("5257")), "document.figures.distanceMeters")
        assertRefused(withFigure("distanceMeters", JsonUnquotedLiteral("1e999")), "document.figures.distanceMeters")
        assertRefused(withFigure("distanceMeters", JsonUnquotedLiteral("NaN")), "document.figures.distanceMeters")
        assertRefused(withFigure("distanceMeters", JsonUnquotedLiteral("0x10")), "document.figures.distanceMeters")
        assertRefused(withFigure("distanceMeters", JsonPrimitive(-1)), "is below")
        assertRefused(withFigure("durationSeconds", JsonPrimitive(true)), "document.figures.durationSeconds")
    }

    @Test
    fun theLowestAndHighestHeightsMayBeNegative() {
        val hike = hike(withFigure("lowestMeters", JsonPrimitive(-28.5)))
        assertThat(hike.figures.lowestMeters).isEqualTo(-28.5)
    }

    // Places

    @Test
    fun aPlaceMustBeOnTheGlobeNamedAndKinded() {
        assertRefused(withPlace("latitude", JsonPrimitive(90.5)), "document.places[0] is off the globe")
        assertRefused(withPlace("longitude", JsonPrimitive(-181)), "document.places[0].longitude")
        assertRefused(withPlace("name", JsonPrimitive("")), "document.places[0].name")
        assertRefused(withPlace("kind", JsonPrimitive("k".repeat(33))), "document.places[0].kind")
        assertRefused(withPlace("note", JsonPrimitive("n".repeat(1025))), "document.places[0].note")
        assertRefused(withTop("places", JsonArray(listOf(JsonPrimitive(1)))), "document.places[0] is not an object")
    }

    @Test
    fun aKindThisAppDoesNotDrawIsAPlainPinKeptAsSent() {
        val place = hike(withPlace("kind", JsonPrimitive("bench"))).places.single()
        assertThat(place.kind).isEqualTo("bench")
        assertThat(place.symbol).isNull()
    }

    @Test
    fun moreThan500PlacesAreRefused() {
        val place = walk.getValue("places").jsonArray[0]
        assertThat(hike(withTop("places", JsonArray(List(500) { place }))).places).hasSize(500)
        assertRefused(withTop("places", JsonArray(List(501) { place })), "more than 500 places")
    }

    // A hostile document inside the limit

    @Test(timeout = HOSTILE_READ_MILLIS)
    fun aLongRunOfSpacesInsideATextIsMeasuredInOnePass() {
        // A trim that tries every start of the run in turn takes minutes over this one title.
        val spaced = "a" + " ".repeat(SharedHikeDocument.MAXIMUM_BYTES / 2) + "b"
        assertRefused(withTop("title", JsonPrimitive(spaced)), "document.title")
        assertRefused(withPlace("note", JsonPrimitive(spaced)), "document.places[0].note")
    }

    @Test(timeout = HOSTILE_READ_MILLIS)
    fun nestingAsDeepAsTheLimitAllowsIsRefusedWithoutOverflowingTheStack() {
        val depth = SharedHikeDocument.MAXIMUM_BYTES / 2 - 1
        val nested = "[".repeat(depth) + "]".repeat(depth)
        assertThat(read(nested)).isInstanceOf(SharedHikeDocumentRead.Refused::class.java)
        assertRefused("[".repeat(SharedHikeDocument.MAXIMUM_BYTES), "not JSON")
        val halfway = nested.substring(depth / 2, depth + depth / 2)
        val buried = walk.toString().dropLast(1) + ",\"comingLater\":$halfway}"
        assertThat(read(buried)).isInstanceOf(SharedHikeDocumentRead.Refused::class.java)
    }

    @Test(timeout = HOSTILE_READ_MILLIS)
    fun aNumberOfEveryDigitTheLimitHoldsIsReadOrRefusedInTime() {
        val digits = SharedHikeDocument.MAXIMUM_BYTES - 4_096
        assertRefused(withFigure("distanceMeters", JsonUnquotedLiteral("1" + "0".repeat(digits))), "is not a number")
        val tiny = hike(withFigure("distanceMeters", JsonUnquotedLiteral("0." + "0".repeat(digits) + "1")))
        assertThat(tiny.figures.distanceMeters).isEqualTo(0.0)
    }

    @Test
    fun theLargestDifferencesAddUpWithoutOverflowAndAreRefused() {
        // The largest difference seven chunks hold, again and again: no sum wraps around.
        val largest = "~".repeat(6) + "^"
        assertRefused(withLine("elevations", JsonPrimitive(largest.repeat(49))), "a height no place on Earth has")
        assertRefused(withLine("points", JsonPrimitive(largest.repeat(2 * 49))), "a point off the globe")
        assertRefused(withLine("points", JsonPrimitive("~".repeat(7) + "?")), "is not a polyline")
    }

    @Test
    fun aKeyWrittenTwiceReadsAsItsLastValueAsTheWebReaderReadsIt() {
        val text = walk.toString().dropLast(1) + ",\"title\":\"Second\"}"
        assertThat(hike(text).title).isEqualTo("Second")
    }

    @Test
    fun aVersionThatIsNoWholeNumberIsNoNewerVersion() {
        assertRefused(withTop("version", JsonPrimitive(1.5)), "document.version")
        assertThat(read(withTop("version", JsonPrimitive(1.0))).let { it is SharedHikeDocumentRead.Read }).isTrue()
    }

    private companion object {
        /** Far longer than a linear read of 512 KiB takes, and far shorter than a quadratic one. */
        const val HOSTILE_READ_MILLIS = 20_000L
    }
}
