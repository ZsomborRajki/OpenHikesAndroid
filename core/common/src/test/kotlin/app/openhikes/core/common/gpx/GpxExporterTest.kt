package app.openhikes.core.common.gpx

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test

class GpxExporterTest {
    @Test
    fun roundTripsPauseBoundariesAndEscapesXmlUnderCommaDecimalLocale() {
        val hike = samplePausedHikeWithSpecialChars()
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        val exported = try {
            GpxExporter.export(hike, ZoneOffset.UTC)
        } finally {
            Locale.setDefault(previousLocale)
        }

        assertThat(exported.xml).contains("lat=\"47.7184200\"")
        assertThat(exported.xml).contains("<name>Ridge &amp; Valley &lt;Loop&gt;</name>")
        assertThat(exported.xml).doesNotContain("\u0007")
        assertThat(exported.fileName).endsWith("-2026-01-01.gpx")
        assertThat(exported.fileName).doesNotContain("<")

        val reparsed = (GpxParser.parseSingle(exported.xml.encodeToByteArray()) as GpxParseResult.Success).value
        assertThat(reparsed.route).hasSize(4)
        assertThat(reparsed.route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(reparsed.places.map { it.name }).containsExactly("Spring & Fountain")
    }

    private fun samplePausedHikeWithSpecialChars(): Hike = Hike(
        id = HikeId("h1"),
        title = "Ridge & Valley <Loop> \"West\"",
        customName = "Ridge & Valley <Loop>\u0007",
        distanceMeters = 2500.0,
        dateEpochMillis = 1_767_225_600_000L, // 2026-01-01T00:00:00Z
        trackDescription = "Steep & scenic",
        author = "Ada",
        keywords = "ridge",
        route = listOf(
            RouteCoordinate(
                47.718420,
                12.831774,
                elevationMeters = 533.5,
                timestampEpochMillis = 1_767_225_600_000L
            ),
            RouteCoordinate(
                47.719219,
                12.830877,
                elevationMeters = 542.0,
                timestampEpochMillis = 1_767_225_900_000L
            ),
            RouteCoordinate(
                latitude = 47.730000,
                longitude = 12.850000,
                elevationMeters = 620.0,
                timestampEpochMillis = 1_767_229_200_000L,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(
                47.730800,
                12.850900,
                elevationMeters = 635.0,
                timestampEpochMillis = 1_767_229_500_000L
            )
        ),
        places = listOf(
            TrailPoint(
                id = "w1",
                hikeId = HikeId("h1"),
                coordinate = GeoCoordinate(47.7185, 12.8318),
                name = "Spring & Fountain"
            )
        )
    )

    @Test
    fun capsExportFilenameWithinPosixByteLimitAndTruncatesReservedChars() {
        val longEmojiTitle = "path/with:reserved?" + "\uD83E\uDD7E".repeat(80)
        val hike = Hike(
            id = HikeId("h2"),
            title = longEmojiTitle,
            distanceMeters = 100.0,
            dateEpochMillis = 1_767_225_600_000L
        )
        val fileName = GpxExporter.fileName(hike, ZoneOffset.UTC)

        assertThat(fileName.toByteArray(Charsets.UTF_8).size).isAtMost(255)
        assertThat(fileName).doesNotContain("/")
        assertThat(fileName).doesNotContain(":")
        assertThat(fileName).doesNotContain("?")
        assertThat(fileName).endsWith("-2026-01-01.gpx")
    }

    @Test
    fun preservesSupplementaryUnicodeCharactersIncludingLowSurrogateBitPattern() {
        val cjkSupplementary = "\uD876\uDC40" // U+2D840 (low 16 bits 0xD840 fall in surrogate range!)
        val bootEmoji = "\uD83E\uDD7E" // U+1F97E
        val titleWithSupplementary = "Mount $cjkSupplementary $bootEmoji"
        val hike = Hike(
            id = HikeId("h3"),
            title = "$titleWithSupplementary\u0007\uFFFE\uFFFF",
            distanceMeters = 500.0,
            dateEpochMillis = 1_767_225_600_000L,
            trackDescription = "Pass $cjkSupplementary",
            route = listOf(
                RouteCoordinate(47.718420, 12.831774, elevationMeters = 533.5),
                RouteCoordinate(47.719219, 12.830877, elevationMeters = 542.0)
            ),
            places = listOf(
                TrailPoint(
                    id = "w1",
                    hikeId = HikeId("h3"),
                    coordinate = GeoCoordinate(47.7185, 12.8318),
                    name = "Spring $cjkSupplementary",
                    note = "Note $bootEmoji"
                )
            )
        )

        val exported = GpxExporter.export(hike, ZoneOffset.UTC)
        assertThat(exported.xml).contains(titleWithSupplementary)
        assertThat(exported.xml).contains("Pass $cjkSupplementary")
        assertThat(exported.xml).doesNotContain("\u0007")
        assertThat(exported.xml).doesNotContain("\uFFFE")
        assertThat(exported.xml).doesNotContain("\uFFFF")

        val reparsed = (GpxParser.parseSingle(exported.xml.encodeToByteArray()) as GpxParseResult.Success).value
        assertThat(reparsed.name).isEqualTo(titleWithSupplementary)
        assertThat(reparsed.trackDescription).isEqualTo("Pass $cjkSupplementary")
        assertThat(reparsed.places.single().name).isEqualTo("Spring $cjkSupplementary")
        assertThat(reparsed.places.single().note).isEqualTo("Note $bootEmoji")
    }

    @Test
    fun roundTripsOsmPlaceLinkHrefThroughExportAndImport() {
        val hike = Hike(
            id = HikeId("h-osm"),
            title = "Thumsee Loop",
            distanceMeters = 500.0,
            dateEpochMillis = 1_767_225_600_000L,
            route = listOf(
                RouteCoordinate(47.71842, 12.83177),
                RouteCoordinate(47.72150, 12.82950)
            ),
            places = listOf(
                TrailPoint(
                    id = "w-osm",
                    hikeId = HikeId("h-osm"),
                    coordinate = GeoCoordinate(47.7200, 12.8300),
                    name = "Thumsee Spring",
                    symbol = TrailPlaceSymbol.WATER.rawValue,
                    osm = TrailPlaceOsm(elementType = "node", elementId = 123456L)
                )
            )
        )

        val exported = GpxExporter.export(hike, ZoneOffset.UTC)
        assertThat(exported.xml).contains("<link href=\"https://www.openstreetmap.org/node/123456\"/>")

        val reparsed = (GpxParser.parseSingle(exported.xml.encodeToByteArray()) as GpxParseResult.Success).value
        val place = reparsed.places.single()
        assertThat(place.name).isEqualTo("Thumsee Spring")
        assertThat(place.symbol).isEqualTo("Water")
        assertThat(place.osm).isEqualTo(TrailPlaceOsm(elementType = "node", elementId = 123456L))
    }

    @Test
    fun boundedUtf8ExportMatchesExportXmlAndRespectsExactByteCeiling() {
        val hike = samplePausedHikeWithSpecialChars().copy(
            title = "Ridge \uD83C\uDDE6\uD83C\uDDF9 Loop",
            customName = "Ridge \uD83C\uDDE6\uD83C\uDDF9 Loop"
        )
        val expected = GpxExporter.exportXml(hike).toByteArray(Charsets.UTF_8)

        assertThat(GpxExporter.countUtf8Bytes(hike, maxBytes = expected.size.toLong()))
            .isEqualTo(expected.size.toLong())
        assertThat(GpxExporter.countUtf8Bytes(hike, maxBytes = expected.size.toLong() - 1L)).isNull()
        assertThat(GpxExporter.exportUtf8Bounded(hike, maxBytes = expected.size.toLong())).isEqualTo(expected)
        assertThat(GpxExporter.exportUtf8Bounded(hike, maxBytes = expected.size.toLong() - 1L)).isNull()
        assertThat(GpxExporter.fitsUtf8Bytes(hike, maxBytes = expected.size.toLong())).isTrue()
        assertThat(GpxExporter.fitsUtf8Bytes(hike, maxBytes = expected.size.toLong() - 1L)).isFalse()
    }
}
