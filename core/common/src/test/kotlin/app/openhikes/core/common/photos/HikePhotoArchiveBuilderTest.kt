package app.openhikes.core.common.photos

import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPoint
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HikePhotoArchiveBuilderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val hikeId = HikeId("hike-archive")
    private val baseMillis = Instant.parse("2026-07-10T08:00:00Z").toEpochMilli()

    @Test
    fun buildsZipArchiveWithGpxLinksUnanchoredPhotosAndCommonsCredits() {
        val hike = sampleArchiveHike()
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val readBytes: (HikePhoto) -> ByteArray? = { photo ->
            when (photo.id) {
                "p-1" -> fakeJpeg
                "p-2" -> fakePng
                else -> null
            }
        }

        // Without explicit approval for the missing file p-3, building refuses and reports exact counts.
        val refused = assertThrows(HikeArchivePhotosUnavailableException::class.java) {
            HikePhotoArchiveBuilder.build(hike = hike, readPhotoBytes = readBytes, zoneId = ZoneOffset.UTC)
        }
        assertThat(refused.availability.includedPhotoIds).containsExactly("p-1", "p-2")
        assertThat(refused.availability.missingPhotoIds).containsExactly("p-3")
        assertThat(refused.availability.isPartial).isTrue()

        val archive = HikePhotoArchiveBuilder.build(
            hike = hike,
            readPhotoBytes = readBytes,
            zoneId = ZoneOffset.UTC,
            allowedMissingPhotoIds = setOf("p-3")
        )

        assertThat(archive.fileName).isEqualTo("Thumsee Loop-2026-07-10.zip")
        val entries = unzip(archive.zipBytes)
        assertThat(entries.keys).containsExactly(
            "Thumsee Loop-2026-07-10/Thumsee Loop-2026-07-10.gpx",
            "Thumsee Loop-2026-07-10/Photos/photo-1.jpeg",
            "Thumsee Loop-2026-07-10/Photos/photo-2.png",
            "Thumsee Loop-2026-07-10/Credits.txt",
            "Thumsee Loop-2026-07-10/Credits.json"
        )
        assertThat(entries["Thumsee Loop-2026-07-10/Photos/photo-1.jpeg"]).isEqualTo(fakeJpeg)
        assertThat(entries["Thumsee Loop-2026-07-10/Photos/photo-2.png"]).isEqualTo(fakePng)

        val gpx = entries.getValue("Thumsee Loop-2026-07-10/Thumsee Loop-2026-07-10.gpx").toString(Charsets.UTF_8)
        assertThat(gpx).contains("<link href=\"Photos/photo-1.jpeg\"/>")
        assertThat(gpx).doesNotContain("Photos/photo-2.png")
        assertThat(gpx).doesNotContain("Photos/photo-3")

        val credits = entries.getValue("Thumsee Loop-2026-07-10/Credits.txt").toString(Charsets.UTF_8)
        assertThat(credits).contains("Alex Trail")
        assertThat(credits).contains("CC BY-SA 4.0")
        val data = entries.getValue("Thumsee Loop-2026-07-10/Credits.json")
        assertThat(HikeArchiveCredits.read(data = data, text = null, maxEntries = 10).keys)
            .containsExactly("Photos/photo-1.jpeg")
    }

    @Test
    fun writeStreamingStreamsPhotosOneAtATimeAndMatchesBuildEntries() {
        val hike = sampleArchiveHike()
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val openStreams = AtomicInteger(0)
        val maxConcurrentOpen = AtomicInteger(0)
        val bytesById = mapOf("p-1" to fakeJpeg, "p-2" to fakePng)

        val expectedFileName = HikePhotoArchiveBuilder.fileName(hike, ZoneOffset.UTC)
        assertThat(expectedFileName).isEqualTo("Thumsee Loop-2026-07-10.zip")

        val output = ByteArrayOutputStream()
        HikePhotoArchiveBuilder.writeStreaming(
            hike = hike,
            stem = HikePhotoArchiveBuilder.archiveStem(hike, ZoneOffset.UTC),
            hasPhoto = { photo -> bytesById.containsKey(photo.id) },
            openPhotoStream = { photo ->
                bytesById[photo.id]?.let { bytes ->
                    val nowOpen = openStreams.incrementAndGet()
                    maxConcurrentOpen.accumulateAndGet(nowOpen, ::maxOf)
                    object : FilterInputStream(ByteArrayInputStream(bytes)) {
                        override fun close() {
                            super.close()
                            openStreams.decrementAndGet()
                        }
                    }
                }
            },
            output = output,
            allowedMissingPhotoIds = setOf("p-3")
        )

        assertThat(openStreams.get()).isEqualTo(0)
        assertThat(maxConcurrentOpen.get()).isEqualTo(1)
        val streamedEntries = unzip(output.toByteArray())
        val builtArchive = HikePhotoArchiveBuilder.build(
            hike = hike,
            readPhotoBytes = { photo -> bytesById[photo.id] },
            zoneId = ZoneOffset.UTC,
            allowedMissingPhotoIds = setOf("p-3")
        )
        assertThat(streamedEntries.keys).isEqualTo(unzip(builtArchive.zipBytes).keys)
        assertThat(streamedEntries["Thumsee Loop-2026-07-10/Photos/photo-1.jpeg"]).isEqualTo(fakeJpeg)
        assertThat(streamedEntries["Thumsee Loop-2026-07-10/Photos/photo-2.png"]).isEqualTo(fakePng)
    }

    @Test
    fun unanchoredPhotosRefuseSilentDropsAndNeverWriteGpxOnlyZip() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val p1 = HikePhoto(id = "u-1", hikeId = hikeId, capturedAtEpochMillis = baseMillis + 60_000L, coordinate = null)
        val p2 =
            HikePhoto(id = "u-2", hikeId = hikeId, capturedAtEpochMillis = baseMillis + 120_000L, coordinate = null)
        val hike = bareHike(pointCount = 2).copy(title = "Hill", photos = listOf(p1, p2))

        // 2 of 2 available: succeeds without approval.
        val full = HikePhotoArchiveBuilder.build(hike = hike, readPhotoBytes = { fakeJpeg }, zoneId = ZoneOffset.UTC)
        assertThat(unzip(full.zipBytes).keys).containsExactly(
            "Hill-2026-07-10/Hill-2026-07-10.gpx",
            "Hill-2026-07-10/Photos/photo-1.jpeg",
            "Hill-2026-07-10/Photos/photo-2.jpeg"
        )

        // 1 of 2 available: refuses without approval, writes 1 photo with explicit approval.
        val oneMissing = assertThrows(HikeArchivePhotosUnavailableException::class.java) {
            HikePhotoArchiveBuilder.prepareArchive(hike = hike, hasPhoto = { it.id == "u-1" })
        }
        assertThat(oneMissing.availability.includedPhotoIds).containsExactly("u-1")
        assertThat(oneMissing.availability.missingPhotoIds).containsExactly("u-2")

        val partial = HikePhotoArchiveBuilder.build(
            hike = hike,
            readPhotoBytes = { if (it.id == "u-1") fakeJpeg else null },
            zoneId = ZoneOffset.UTC,
            allowedMissingPhotoIds = setOf("u-2")
        )
        assertThat(unzip(partial.zipBytes).keys).containsExactly(
            "Hill-2026-07-10/Hill-2026-07-10.gpx",
            "Hill-2026-07-10/Photos/photo-1.jpeg"
        )

        // 0 of 2 available: refuses even when all missing IDs are passed, never writing a GPX-only ZIP.
        val noneAvailable = assertThrows(HikeArchivePhotosUnavailableException::class.java) {
            HikePhotoArchiveBuilder.prepareArchive(
                hike = hike,
                hasPhoto = { false },
                allowedMissingPhotoIds = setOf("u-1", "u-2")
            )
        }
        assertThat(noneAvailable.availability.hasIncludedPhotos).isFalse()
        assertThat(noneAvailable.availability.missingPhotoIds).containsExactly("u-1", "u-2")
    }

    @Test
    fun distinguishesPlaceOnlyMarkersFromMissingOriginals() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val marker = HikePhoto(
            id = "marker-1",
            hikeId = hikeId,
            capturedAtEpochMillis = baseMillis + 60_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            isPlaceOnly = true
        )
        val ordinary = HikePhoto(
            id = "real-1",
            hikeId = hikeId,
            capturedAtEpochMillis = baseMillis + 120_000L,
            coordinate = GeoCoordinate(47.7190, 12.8325),
            isPlaceOnly = false
        )

        // Markers only: zero expected and zero available, refused without writing a GPX-only ZIP.
        val markersOnlyHike = bareHike(pointCount = 2).copy(photos = listOf(marker))
        val markersOnlyError = assertThrows(HikeArchivePhotosUnavailableException::class.java) {
            HikePhotoArchiveBuilder.prepareArchive(hike = markersOnlyHike, hasPhoto = { true })
        }
        assertThat(markersOnlyError.availability.includedPhotoIds).isEmpty()
        assertThat(markersOnlyError.availability.missingPhotoIds).isEmpty()

        // Ordinary photo on disk + place-only marker: complete without partial approval, marker kept in GPX.
        val mixedHike = bareHike(pointCount = 2).copy(title = "Mixed", photos = listOf(marker, ordinary))
        val mixedArchive = HikePhotoArchiveBuilder.build(
            hike = mixedHike,
            readPhotoBytes = { if (it.id == "real-1") fakeJpeg else null },
            zoneId = ZoneOffset.UTC
        )
        val entries = unzip(mixedArchive.zipBytes)
        assertThat(entries.keys).containsExactly(
            "Mixed-2026-07-10/Mixed-2026-07-10.gpx",
            "Mixed-2026-07-10/Photos/photo-1.jpeg"
        )
        val gpx = entries.getValue("Mixed-2026-07-10/Mixed-2026-07-10.gpx").toString(Charsets.UTF_8)
        val parsed = GpxParser.parseSingle(gpx.toByteArray(Charsets.UTF_8)) as GpxParseResult.Success
        assertThat(parsed.value.photos).hasSize(2)
        assertThat(parsed.value.photos.mapNotNull { it.archiveHref }).containsExactly("Photos/photo-1.jpeg")
    }

    private fun sampleArchiveHike(): Hike {
        val anchored = HikePhoto(
            id = "p-1",
            hikeId = hikeId,
            capturedAtEpochMillis = baseMillis + 60_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            importedAuthorName = "Alex Trail",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
            )
        )
        val unanchored = HikePhoto(
            id = "p-2",
            hikeId = hikeId,
            capturedAtEpochMillis = baseMillis + 120_000L,
            pathExtension = "png",
            coordinate = null
        )
        val missingFile = HikePhoto(
            id = "p-3",
            hikeId = hikeId,
            capturedAtEpochMillis = baseMillis + 180_000L,
            coordinate = GeoCoordinate(47.7190, 12.8325)
        )
        return Hike(
            id = hikeId,
            title = "Thumsee Loop",
            distanceMeters = 500.0,
            dateEpochMillis = baseMillis,
            route = listOf(
                RouteCoordinate(47.7180, 12.8310, timestampEpochMillis = baseMillis),
                RouteCoordinate(47.7195, 12.8330, timestampEpochMillis = baseMillis + 300_000L)
            ),
            photos = listOf(anchored, unanchored, missingFile)
        )
    }

    @Test
    fun gpxRoundTripImportsPhotoWaypointsWithoutCreatingPlaces() {
        val photo = HikePhoto(
            id = "p-1",
            hikeId = hikeId,
            capturedAtEpochMillis = baseMillis + 60_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            importedAuthorName = "Maria Alpine"
        )
        val hike = Hike(
            id = hikeId,
            title = "Photo Roundtrip",
            distanceMeters = 400.0,
            dateEpochMillis = baseMillis,
            route = listOf(
                RouteCoordinate(47.7180, 12.8310),
                RouteCoordinate(47.7195, 12.8330)
            ),
            photos = listOf(photo)
        )

        val xml = GpxExporter.exportXml(hike)
        val parsed = GpxParser.parseSingle(xml.toByteArray(Charsets.UTF_8)) as GpxParseResult.Success

        assertThat(parsed.value.places).isEmpty()
        assertThat(parsed.value.photos).hasSize(1)
        val importedPhoto = parsed.value.photos.first()
        assertThat(importedPhoto.capturedAtEpochMillis).isEqualTo(baseMillis + 60_000L)
        assertThat(importedPhoto.coordinate.latitude).isWithin(1e-5).of(47.7185)
        assertThat(importedPhoto.authorName).isEqualTo("Maria Alpine")
    }

    @Test
    fun rejects260kTimestampedAndElevationPointsPassingOldPlacePhotoCountCheck() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val hike = timestampedHike(pointCount = 260_000).copy(
            photos = listOf(
                HikePhoto(
                    id = "p-1",
                    hikeId = hikeId,
                    capturedAtEpochMillis = baseMillis + 1_000L,
                    coordinate = GeoCoordinate(47.7185, 12.8318)
                )
            )
        )

        assertThat(HikeArchiveLimits.fitsArchive(hike)).isFalse()
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.validate(
                hike = hike,
                hasPhoto = { true },
                photoByteCount = { fakeJpeg.size.toLong() }
            )
        }
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.build(hike = hike, readPhotoBytes = { fakeJpeg }, zoneId = ZoneOffset.UTC)
        }
    }

    @Test
    fun timestampedPointsJustUnderGpxCeilingExportAndRoundTripCleanly() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val hike = timestampedHike(pointCount = 250_000).copy(
            photos = listOf(
                HikePhoto(
                    id = "p-1",
                    hikeId = hikeId,
                    capturedAtEpochMillis = baseMillis + 1_000L,
                    coordinate = GeoCoordinate(47.7185, 12.8318)
                )
            )
        )
        assertThat(HikeArchiveLimits.fitsArchive(hike)).isTrue()

        val out = ByteArrayOutputStream()
        HikePhotoArchiveBuilder.writeStreaming(
            hike = hike,
            stem = HikePhotoArchiveBuilder.archiveStem(hike, ZoneOffset.UTC),
            hasPhoto = { true },
            photoByteCount = { fakeJpeg.size.toLong() },
            openPhotoStream = { ByteArrayInputStream(fakeJpeg) },
            output = out
        )

        val staging = temporaryFolder.newFolder("staging-250k")
        val read = HikeArchiveReader.read(ByteArrayInputStream(out.toByteArray()), staging)
        assertThat(read).isInstanceOf(GpxParseResult.Success::class.java)
        val contents = (read as GpxParseResult.Success).value
        assertThat(contents.gpxBytes.size).isAtMost(GpxImportLimits.STANDARD_MAX_FILE_SIZE_BYTES)
        val parsed = GpxParser.parseSingle(contents.gpxBytes, HikeArchiveLimits().toGpxImportLimits())
        assertThat(parsed).isInstanceOf(GpxParseResult.Success::class.java)
        val track = (parsed as GpxParseResult.Success).value
        assertThat(track.route).hasSize(250_000)
        assertThat(track.photos).hasSize(1)
        assertThat(contents.photoFileFor(track.photos.single().archiveHref!!)?.readBytes()).isEqualTo(fakeJpeg)
    }

    @Test
    fun enforcesPointCountLimitAcrossTrackPointsPlacesAndAnchoredPhotos() {
        val atLimit = bareHike(pointCount = 499_998).copy(
            places = listOf(TrailPoint(id = "pl-1", hikeId = hikeId, coordinate = GeoCoordinate(47.7185, 12.8318))),
            photos = listOf(
                HikePhoto(
                    id = "p-1",
                    hikeId = hikeId,
                    capturedAtEpochMillis = baseMillis + 1_000L,
                    coordinate = GeoCoordinate(47.7185, 12.8318)
                )
            )
        )
        val overByOnePoint = atLimit.copy(route = atLimit.route + RouteCoordinate(47.7181, 12.8311))
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())

        assertThat(HikeArchiveLimits.fitsArchive(atLimit)).isTrue()
        assertThat(HikeArchiveLimits.fitsArchive(overByOnePoint)).isFalse()

        val out = ByteArrayOutputStream()
        HikePhotoArchiveBuilder.writeStreaming(
            hike = atLimit,
            stem = HikePhotoArchiveBuilder.archiveStem(atLimit, ZoneOffset.UTC),
            hasPhoto = { true },
            photoByteCount = { fakeJpeg.size.toLong() },
            openPhotoStream = { ByteArrayInputStream(fakeJpeg) },
            output = out
        )
        val contents = (
            HikeArchiveReader.read(
                ByteArrayInputStream(out.toByteArray()),
                temporaryFolder.newFolder("staging-500k")
            ) as GpxParseResult.Success
            ).value
        val parsed = GpxParser.parseSingle(contents.gpxBytes, HikeArchiveLimits().toGpxImportLimits())
        assertThat(parsed).isInstanceOf(GpxParseResult.Success::class.java)
        assertThat((parsed as GpxParseResult.Success).value.route).hasSize(499_998)

        val streamOut = ByteArrayOutputStream()
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.writeStreaming(
                hike = overByOnePoint,
                stem = HikePhotoArchiveBuilder.archiveStem(overByOnePoint, ZoneOffset.UTC),
                hasPhoto = { true },
                photoByteCount = { fakeJpeg.size.toLong() },
                openPhotoStream = { ByteArrayInputStream(fakeJpeg) },
                output = streamOut
            )
        }
        assertThat(streamOut.size()).isEqualTo(0)
    }

    @Test
    fun enforcesPerPhotoLimitAtAndJustOver64MiBWhileStreamingBoundedly() {
        val hike = bareHike(pointCount = 2).copy(
            photos = listOf(HikePhoto(id = "big", hikeId = hikeId, capturedAtEpochMillis = baseMillis + 1_000L))
        )
        val exactCap = HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES
        val overCap = exactCap + 1L

        val okOut = ByteArrayOutputStream()
        HikePhotoArchiveBuilder.writeStreaming(
            hike = hike,
            stem = "exact",
            hasPhoto = { true },
            photoByteCount = { null },
            openPhotoStream = { ZeroStream(exactCap) },
            output = okOut
        )
        val staging = temporaryFolder.newFolder("staging-64m")
        val read = HikeArchiveReader.read(ByteArrayInputStream(okOut.toByteArray()), staging)
        assertThat(read).isInstanceOf(GpxParseResult.Success::class.java)
        assertThat((read as GpxParseResult.Success).value.photoFiles.values.single().length()).isEqualTo(exactCap)

        // With declared size, preflight rejects before touching the output stream.
        val preflightOut = ByteArrayOutputStream()
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.writeStreaming(
                hike = hike,
                stem = "over-declared",
                hasPhoto = { true },
                photoByteCount = { overCap },
                openPhotoStream = { ZeroStream(overCap) },
                output = preflightOut
            )
        }
        assertThat(preflightOut.size()).isEqualTo(0)

        // Without declared size, bounded streaming aborts before writing past the cap.
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.writeStreaming(
                hike = hike,
                stem = "over-streamed",
                hasPhoto = { true },
                photoByteCount = { null },
                openPhotoStream = { ZeroStream(overCap) },
                output = ByteArrayOutputStream()
            )
        }
    }

    @Test
    fun includesCreditsInAggregateLimitAtAndJustOverBoundary() {
        val hike = sampleCreditedArchiveHike()
        val bytesById = mapOf("p-1" to ByteArray(128) { 0x11 }, "p-2" to ByteArray(256) { 0x22 })
        val entries = unzip(HikePhotoArchiveBuilder.build(hike, { bytesById[it.id] }, ZoneOffset.UTC).zipBytes)
        val exactTotalBytes = entries.values.sumOf { it.size.toLong() }
        assertThat(entries.entries.single { it.key.endsWith("Credits.txt") }.value).isNotEmpty()

        val exactLimits = HikeArchiveLimits(maxTotalBytes = exactTotalBytes)
        val overByOneLimits = HikeArchiveLimits(maxTotalBytes = exactTotalBytes - 1L)
        val stem = HikePhotoArchiveBuilder.archiveStem(hike, ZoneOffset.UTC)
        val okOut = ByteArrayOutputStream()
        HikePhotoArchiveBuilder.writeStreaming(
            hike = hike,
            stem = stem,
            hasPhoto = { bytesById.containsKey(it.id) },
            photoByteCount = { bytesById[it.id]?.size?.toLong() },
            openPhotoStream = { bytesById[it.id]?.let(::ByteArrayInputStream) },
            output = okOut,
            limits = exactLimits
        )
        assertThat(
            HikeArchiveReader.read(
                ByteArrayInputStream(okOut.toByteArray()),
                temporaryFolder.newFolder("staging-exact-total"),
                exactLimits
            )
        ).isInstanceOf(GpxParseResult.Success::class.java)
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.validate(
                hike = hike,
                stem = stem,
                hasPhoto = { bytesById.containsKey(it.id) },
                photoByteCount = { bytesById[it.id]?.size?.toLong() },
                limits = overByOneLimits
            )
        }
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.writeStreaming(
                hike = hike,
                stem = stem,
                hasPhoto = { bytesById.containsKey(it.id) },
                openPhotoStream = { bytesById[it.id]?.let(::ByteArrayInputStream) },
                output = ByteArrayOutputStream(),
                limits = overByOneLimits
            )
        }
    }

    private fun sampleCreditedArchiveHike(): Hike = sampleArchiveHike().copy(
        photos = listOf(
            HikePhoto(
                id = "p-1",
                hikeId = hikeId,
                capturedAtEpochMillis = baseMillis + 60_000L,
                coordinate = GeoCoordinate(47.7185, 12.8318),
                importedAuthorName = "Alex Trail",
                license = HikePhotoLicense(
                    name = "CC BY-SA 4.0",
                    url = "https://creativecommons.org/licenses/by-sa/4.0/",
                    sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
                )
            ),
            HikePhoto(
                id = "p-2",
                hikeId = hikeId,
                capturedAtEpochMillis = baseMillis + 120_000L,
                pathExtension = "png"
            )
        )
    )

    @Test
    fun rejects33x64MiBPhotosOverDefault2GiBLimitInPreflight() {
        val tooManyBytesHike = bareHike(pointCount = 2).copy(
            photos = (1..33).map { index ->
                HikePhoto(id = "big-$index", hikeId = hikeId, capturedAtEpochMillis = baseMillis + index * 1_000L)
            }
        )
        assertThrows(HikeArchiveTooLargeException::class.java) {
            HikePhotoArchiveBuilder.validate(
                hike = tooManyBytesHike,
                hasPhoto = { true },
                photoByteCount = { HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES }
            )
        }
    }

    @Test
    fun failsInsteadOfSilentlyDroppingPhotoWhenStreamVanishesMidWrite() {
        val hike = sampleArchiveHike()
        val vanished = assertThrows(HikeArchivePhotosUnavailableException::class.java) {
            HikePhotoArchiveBuilder.writeStreaming(
                hike = hike,
                stem = HikePhotoArchiveBuilder.archiveStem(hike, ZoneOffset.UTC),
                hasPhoto = { it.id != "p-3" },
                openPhotoStream = { if (it.id == "p-1") ByteArrayInputStream(byteArrayOf(1, 2, 3)) else null },
                output = ByteArrayOutputStream(),
                allowedMissingPhotoIds = setOf("p-3")
            )
        }
        // The approved p-3 and the vanished p-2 are both reported, so the hiker is asked again.
        assertThat(vanished.availability.includedPhotoIds).containsExactly("p-1")
        assertThat(vanished.availability.missingPhotoIds).containsExactly("p-2", "p-3")
    }

    @Test
    fun refusesWhenAPhotoTheHikerWasPromisedHasLostItsRow() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val p1 = HikePhoto(id = "u-1", hikeId = hikeId, capturedAtEpochMillis = baseMillis + 60_000L)
        val hikeAfterRemoval = bareHike(pointCount = 2).copy(title = "Hill", photos = listOf(p1))

        val removed = assertThrows(HikeArchivePhotosUnavailableException::class.java) {
            HikePhotoArchiveBuilder.prepareArchive(
                hike = hikeAfterRemoval,
                hasPhoto = { true },
                requiredPhotoIds = setOf("u-1", "u-2")
            )
        }
        assertThat(removed.availability.includedPhotoIds).containsExactly("u-1")
        assertThat(removed.availability.missingPhotoIds).containsExactly("u-2")

        // Once the hiker approves leaving it out, the one remaining photo is written.
        val approved = HikePhotoArchiveBuilder.prepareArchive(
            hike = hikeAfterRemoval,
            hasPhoto = { true },
            allowedMissingPhotoIds = setOf("u-2"),
            requiredPhotoIds = setOf("u-1", "u-2")
        )
        val out = ByteArrayOutputStream()
        approved.writeTo(out) { ByteArrayInputStream(fakeJpeg) }
        assertThat(unzip(out.toByteArray()).keys.filter { "/Photos/" in it }).hasSize(1)
    }

    private fun timestampedHike(pointCount: Int): Hike {
        val route = List(pointCount) { index ->
            RouteCoordinate(
                latitude = 47.7180 + index * 0.000001,
                longitude = 12.8310 + index * 0.000001,
                elevationMeters = 530.0 + (index % 100) * 0.5,
                timestampEpochMillis = baseMillis + index * 1_000L
            )
        }
        return Hike(
            id = hikeId,
            title = "Long Recorded Hike",
            distanceMeters = 10_000.0,
            dateEpochMillis = baseMillis,
            route = route
        )
    }

    private fun bareHike(pointCount: Int): Hike {
        val route = List(pointCount) { index ->
            RouteCoordinate(
                latitude = 47.7180 + index * 0.000001,
                longitude = 12.8310 + index * 0.000001
            )
        }
        return Hike(
            id = hikeId,
            title = "Bare Route",
            distanceMeters = 10_000.0,
            dateEpochMillis = baseMillis,
            route = route
        )
    }

    private class ZeroStream(private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            remaining -= 1L
            return 0
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val count = minOf(len.toLong(), remaining).toInt()
            b.fill(0, off, off + count)
            remaining -= count.toLong()
            return count
        }
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                result[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }
}
