package app.openhikes.core.common.gpx

import app.openhikes.core.common.photos.ArchivedPhotoCredit
import app.openhikes.core.common.photos.HikeArchiveCredits
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxPhotoWaypoint
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.parseSingle
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.OutputStream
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

    /** Read as an import reads it, with the clock of the day it is read on. */
    @Test
    fun aHikesTimesDateAndPauseReadBackAsTheyWereWritten() {
        // A recording is dated by the tap on Start, a few seconds before its first fix.
        val firstFix = samplePausedHikeWithSpecialChars().dateEpochMillis
        val sample = samplePausedHikeWithSpecialChars().copy(dateEpochMillis = firstFix - 8_000L)
        val photo = HikePhoto(
            id = "anchored",
            hikeId = sample.id,
            capturedAtEpochMillis = 1_767_225_660_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        )
        // Edit Route leaves points without a time on a timed line, and takes every time off one it turns round.
        val partlyTimed = sample.route.mapIndexed { index, point ->
            if (index == 1) point.copy(timestampEpochMillis = null) else point
        }
        val untimed = sample.route.map { it.copy(timestampEpochMillis = null) }

        val dates = listOf(sample.route to firstFix, partlyTimed to firstFix, untimed to sample.dateEpochMillis)
        for ((route, date) in dates) {
            val hike = sample.copy(route = route, photos = listOf(photo))
            val bytes = GpxExporter.exportXml(hike).encodeToByteArray()
            val readAt = hike.dateEpochMillis + 3_600_000L
            val reopened = (GpxParser.parseSingle(bytes, nowEpochMillis = readAt) as GpxParseResult.Success).value

            assertThat(reopened.route).isEqualTo(route)
            assertThat(reopened.startTimeEpochMillis).isEqualTo(date)
            assertThat(reopened.photos.single().capturedAtEpochMillis).isEqualTo(photo.capturedAtEpochMillis)
        }
    }

    @Test
    fun roundTripsPhotoBylinesWithMiddleDotsAndLicensesIndependently() {
        val sample = samplePausedHikeWithSpecialChars()
        val byline = "Ridge Club · Photo Team"
        val license = HikePhotoLicense(name = "CC BY-SA 4.0", sourceUrl = "https://example.org/ridge")
        val photo = HikePhoto(
            id = "team",
            hikeId = sample.id,
            capturedAtEpochMillis = sample.dateEpochMillis,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            importedAuthorName = byline
        )
        val custom = HikePhotoLicense(name = "Club license · License: Members only", sourceUrl = "")
        val photos = listOf(
            photo,
            photo.copy(id = "licensed", capturedAtEpochMillis = sample.dateEpochMillis + 1_000L, license = license),
            photo.copy(
                id = "unnamed",
                capturedAtEpochMillis = sample.dateEpochMillis + 2_000L,
                importedAuthorName = null,
                license = license
            ),
            photo.copy(id = "custom", capturedAtEpochMillis = sample.dateEpochMillis + 3_000L, license = custom)
        )
        val xml = GpxExporter.exportXml(sample.copy(photos = photos))
        val track = (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value

        assertThat(track.photos.map { it.authorName to it.licenseName })
            .containsExactly(byline to null, byline to license.name, null to license.name, byline to custom.name)
            .inOrder()
        assertThat(track.photos.map { it.sourceUrl })
            .containsExactly(null, license.sourceUrl, license.sourceUrl, null).inOrder()
    }

    @Test
    fun roundTripsBylinesEndingInLicenseWordsWithoutInventingLicenses() {
        val sample = samplePausedHikeWithSpecialChars()
        val authors = listOf(
            "Ridge Club · CC BY Policy Team",
            "Ridge Club · CC0",
            "Ridge Club · GFDL 1.3",
            "Ridge Club · License: Policy Team",
            "Ridge Club · CC BY-NC-SA 3.0 IGO",
            "Ridge Club · CC BY-SA 4.0",
            "Ridge Club · All rights reserved"
        )
        val photos = authors.mapIndexed { index, author ->
            HikePhoto(
                id = "team-$index",
                hikeId = sample.id,
                capturedAtEpochMillis = sample.dateEpochMillis + index,
                coordinate = GeoCoordinate(47.7185, 12.8318),
                importedAuthorName = author
            )
        }
        val xml = GpxExporter.exportXml(sample.copy(photos = photos))
        val track = (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value

        assertThat(track.photos.map { it.authorName }).containsExactlyElementsIn(authors).inOrder()
        assertThat(track.photos.mapNotNull { it.licenseName }).isEmpty()
    }

    @Test
    fun legacyBylinesNeedACompleteLicenseOrACommonsFilePage() {
        val unrelated = "https://example.org/wiki/File:Team.jpg"
        for (suffix in listOf("Photo Team", "CC BY Policy Team", "Public domain group", "CC0 Club", "GFDL Team")) {
            val author = "Ridge Club · $suffix"
            val photo = legacyPhoto(author, unrelated)
            assertThat(photo.authorName).isEqualTo(author)
            assertThat(photo.licenseName).isNull()
            assertThat(photo.sourceUrl).isEqualTo(unrelated)
        }
        for (label in listOf("CC BY-SA 4.0 International", "CC BY 3.0 Unported", "Public domain", "CC0 1.0")) {
            assertThat(legacyPhoto("Ridge Club · $label").licenseName).isEqualTo(label)
        }
        val commons = "https://commons.wikimedia.org/wiki/File:Team.jpg"
        val photo = legacyPhoto("Ridge Club · Photo Team · GFDL", commons)
        assertThat(photo.authorName).isEqualTo("Ridge Club · Photo Team")
        assertThat(photo.licenseName).isEqualTo("GFDL")
    }

    @Test
    fun legacyRestrictionsWithoutSourceLinksStillPreventUncreditedRestore() {
        val restricted = listOf(
            "CC BY-NC-SA 3.0 IGO",
            "CC BY-NC 4.0",
            "CC BY-ND 3.0",
            "CC BY-NC-ND 4.0",
            "CC BY-NC 2.5 AU",
            "CC BY-NC-ND 2.1 JP",
            "CC BY-NC-SA 2.0 Scotland",
            "GFDL",
            "GFDL 1.2",
            "GFDL 1.3 or later",
            "GFDL-1.2-only",
            "All rights reserved"
        )
        for (label in restricted) {
            val photo = legacyPhoto("Ridge Club · Photo Team · $label")
            assertThat(photo.authorName).isEqualTo("Ridge Club · Photo Team")
            assertThat(photo.licenseName).isEqualTo(label)
            assertThat(photo.archiveHref).isEqualTo("Photos/photo-1.jpeg")
            assertThat(HikeArchiveCredits.credit(photo.authorName, photo.licenseName, null, photo.sourceUrl))
                .isEqualTo(ArchivedPhotoCredit.Unusable)
        }
    }

    private fun legacyPhoto(byline: String, source: String? = null): GpxPhotoWaypoint {
        val link = source?.let { """<link href="$it"/>""" }.orEmpty()
        val xml = """
            <gpx>
              <wpt lat="47.7185" lon="12.8318">
                <time>2026-01-01T08:01:00Z</time><name>Photo</name>
                <desc>Photo by $byline</desc>
                <link href="Photos/photo-1.jpeg"/>$link<sym>Photo</sym>
              </wpt>
              <trk><trkseg><trkpt lat="47.7184" lon="12.8317"/><trkpt lat="47.7192" lon="12.8308"/></trkseg></trk>
            </gpx>
        """.trimIndent()
        val track = (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value
        return track.photos.single()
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

    @Test
    fun plainExportMatchesReaderAtExactAndJustOverByteAndPointLimits() {
        val note = "x".repeat(4_080) + "🥾 & <crête>"
        val hike = samplePausedHikeWithSpecialChars().copy(
            trackDescription = note,
            photos = listOf(
                HikePhoto(
                    id = "anchored",
                    hikeId = HikeId("h1"),
                    capturedAtEpochMillis = 1_767_225_600_000L,
                    coordinate = GeoCoordinate(47.7185, 12.8318)
                ),
                HikePhoto(id = "unanchored", hikeId = HikeId("h1"), capturedAtEpochMillis = 1_767_225_600_000L)
            )
        )
        val output = ByteArrayOutputStream()
        val size = GpxExporter.writePlainGpx(hike, output)
        val bytes = output.toByteArray()
        val expected = GpxExporter.exportXml(hike)
        val exact = GpxImportLimits(maxFileSizeBytes = bytes.size, maxPointCount = 6)
        val below = listOf(exact.copy(maxFileSizeBytes = bytes.size - 1), exact.copy(maxPointCount = 5))

        assertThat(bytes).isEqualTo(expected.encodeToByteArray())
        assertThat(output.toString(Charsets.UTF_8)).contains("🥾 &amp; &lt;crête&gt;")
        assertThat(size.utf8Bytes).isEqualTo(bytes.size.toLong())
        assertThat(size.utf8Bytes).isGreaterThan(expected.length.toLong())
        assertThat(size.pointCount).isEqualTo(6L)
        assertThat(size.exceedsImportLimits(exact)).isFalse()
        val reopened = (GpxParser.parseSingle(bytes, exact) as GpxParseResult.Success).value
        assertThat(reopened.trackDescription).isEqualTo(note)
        assertThat(reopened.route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(reopened.photos).hasSize(1)
        for (limit in below) {
            assertThat(size.exceedsImportLimits(limit)).isTrue()
            assertThat(GpxParser.parseSingle(bytes, limit))
                .isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_LARGE))
        }
    }

    @Test
    fun aLongTimedTrackExceedsTheDefaultByteLimitBeforeThePointLimit() {
        val start = 1_700_000_000_000L
        val route = List(260_000) { index ->
            RouteCoordinate(
                latitude = 47 + index * 0.000001,
                longitude = 11.0,
                elevationMeters = 820.0,
                timestampEpochMillis = start + index * 1_000L
            )
        }
        val hike = Hike(
            id = HikeId("long"),
            title = "Hill",
            dateEpochMillis = start,
            distanceMeters = 28_000.0,
            route = route
        )

        val size = OutputStream.nullOutputStream().use { GpxExporter.writePlainGpx(hike, it) }

        assertThat(size.utf8Bytes).isGreaterThan(GpxImportLimits.STANDARD_MAX_FILE_SIZE_BYTES.toLong())
        assertThat(size.pointCount).isEqualTo(260_000L)
        assertThat(size.exceedsImportLimits()).isTrue()
    }

    @Test
    fun compactImportCanExpandPastTheByteLimitWhileRemainingUnderThePointLimit() {
        val compactPoints = List(48) { index ->
            "<trkpt lat='47.$index' lon='11'><ele>820</ele><time>2023-11-14T22:13:00Z</time></trkpt>"
        }
        val compact = compactPoints.chunked(24).joinToString(
            separator = "",
            prefix = "<gpx><trk>",
            postfix = "</trk></gpx>"
        ) { segment -> segment.joinToString("", prefix = "<trkseg>", postfix = "</trkseg>") }.encodeToByteArray()
        val limits = GpxImportLimits(maxFileSizeBytes = compact.size, maxPointCount = 48)
        val track = (GpxParser.parseSingle(compact, limits) as GpxParseResult.Success).value
        val hike = Hike(
            id = HikeId("compact"),
            title = "Hill",
            dateEpochMillis = 1_700_000_000_000L,
            distanceMeters = track.distanceMeters,
            route = track.route
        )
        val output = ByteArrayOutputStream()

        val size = GpxExporter.writePlainGpx(hike, output)
        val bytes = output.toByteArray()

        assertThat(size.pointCount).isEqualTo(48L)
        assertThat(size.exceedsImportLimits(limits)).isTrue()
        assertThat(GpxParser.parseSingle(bytes, limits)).isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_LARGE))
        val full = (GpxParser.parseSingle(bytes) as GpxParseResult.Success).value
        assertThat(full.route).isEqualTo(track.route)
        assertThat(full.route[24].boundary).isEqualTo(RouteBoundary.PAUSED)
    }
}
