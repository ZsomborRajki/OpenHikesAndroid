package app.openhikes.core.common.gpx

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.parseSingle
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Test

class GpxParserTest {
    @Test
    fun parsesMultiSegmentTrackWithPauseBoundaryWaypointsAndFiltersPhotoMarker() {
        val gpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Test" xmlns="http://www.topografix.com/GPX/1/1">
              <metadata>
                <name>Fallback Title</name>
                <desc>Scenic lake walk</desc>
                <author><name>Hiker</name></author>
                <keywords>lake,alpine</keywords>
              </metadata>
              <wpt lat="47.7185" lon="12.8318"><ele>535</ele><name>Trailhead</name></wpt>
              <wpt lat="47.7186" lon="12.8319"><name>Camera</name><sym>Photo</sym></wpt>
              <trk>
                <name>Lake Circuit</name>
                <trkseg>
                  <trkpt lat="47.7184" lon="12.8317"><ele>533</ele><time>2026-01-01T08:00:00Z</time></trkpt>
                  <trkpt lat="47.7192" lon="12.8308"><ele>540</ele><time>2026-01-01T08:05:00Z</time></trkpt>
                </trkseg>
                <trkseg>
                  <trkpt lat="47.7300" lon="12.8500"><ele>620</ele><time>2026-01-01T09:00:00Z</time></trkpt>
                  <trkpt lat="47.7308" lon="12.8509"><ele>630</ele><time>2026-01-01T09:05:00Z</time></trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val result = GpxParser.parseSingle(gpx) as GpxParseResult.Success
        val track = result.value

        assertThat(track.name).isEqualTo("Lake Circuit")
        assertThat(track.author).isEqualTo("Hiker")
        assertThat(track.keywords).isEqualTo("lake,alpine")
        assertThat(track.route).hasSize(4)
        assertThat(track.route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(track.places.map { it.name }).containsExactly("Trailhead")
    }

    @Test
    fun dropsZeroOriginTeleportsAndElevationSpikes() {
        val gpx = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk>
                <trkseg>
                  <trkpt lat="0.0" lon="0.0"><ele>0</ele></trkpt>
                  <trkpt lat="47.7180" lon="12.8300"><ele>530</ele></trkpt>
                  <trkpt lat="47.7182" lon="12.8302"><ele>1500</ele></trkpt>
                  <trkpt lat="10.0" lon="10.0"><ele>535</ele></trkpt>
                  <trkpt lat="47.7185" lon="12.8305"><ele>536</ele></trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val track = (GpxParser.parseSingle(gpx) as GpxParseResult.Success).value
        assertThat(track.route).hasSize(3)
        assertThat(track.route[1].elevationMeters).isNull()
        assertThat(track.route[2].elevationMeters).isEqualTo(536.0)
    }

    @Test
    fun rejectsMultipleTracksOnParseSingleWhileParseAllAssignsWaypointsToNearestTrack() {
        val gpx = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="47.0005" lon="12.0000"><name>South Point</name></wpt>
              <wpt lat="48.0005" lon="13.0000"><name>North Point</name></wpt>
              <trk><name>South</name><trkseg>
                <trkpt lat="47.0000" lon="12.0000"/><trkpt lat="47.0010" lon="12.0000"/>
              </trkseg></trk>
              <trk><name>North</name><trkseg>
                <trkpt lat="48.0000" lon="13.0000"/><trkpt lat="48.0010" lon="13.0000"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val single = GpxParser.parseSingle(gpx) as GpxParseResult.Failure
        assertThat(single.reason).isEqualTo(GpxImportFailure.MULTIPLE_TRACKS)

        val all = (GpxParser.parseAll(gpx) as GpxParseResult.Success).value
        assertThat(all).hasSize(2)
        assertThat(all[0].places.map { it.name }).containsExactly("South Point")
        assertThat(all[1].places.map { it.name }).containsExactly("North Point")
    }

    @Test
    fun parseContentsKeepsEveryTrackOfAThreeTrackFileWithTheWaypointsAlongIt() {
        val contents = (GpxParser.parseContents(THREE_DAY_TRIP) as GpxParseResult.Success).value

        val tracks = contents.tracks.map { it.track }
        assertThat(tracks.map { it.name }).containsExactly("Day 1", null, "Day 3").inOrder()
        assertThat(tracks.first().trackDescription).isEqualTo("Up to the hut")
        // Each track starts at its own first stamp, never at the file's <metadata> time.
        assertThat(tracks.map { it.startTimeEpochMillis })
            .containsExactly(1_782_889_200_000L, 1_782_975_600_000L, 1_783_062_000_000L)
            .inOrder()
        // Never joined: each is only as long as its own two points.
        assertThat(tracks.all { it.distanceMeters < 300.0 }).isTrue()
        assertThat(tracks.map { track -> track.places.map { it.name } })
            .containsExactly(listOf("Hut"), emptyList<String>(), listOf("Spring"))
            .inOrder()
        assertThat(contents.tracks.map { it.placeOffsets })
            .containsExactly(listOf(0), emptyList<Int>(), listOf(1))
            .inOrder()
        assertThat(contents.waypointsOffTrack).isEqualTo(1)
    }

    @Test
    fun aOnePointTrackBesideARealOneLeavesTheFileALoneTrackWithItsWordsAndPlaces() {
        val gpx = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <metadata><name>Thumsee</name></metadata>
              <wpt lat="46.0000" lon="10.0000"><name>Far viewpoint</name></wpt>
              <trk><trkseg>
                <trkpt lat="47.6300" lon="12.8600"/><trkpt lat="47.6320" lon="12.8600"/>
              </trkseg></trk>
              <trk><trkseg><trkpt lat="47.7000" lon="12.8800"/></trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val contents = (GpxParser.parseContents(gpx) as GpxParseResult.Success).value

        val track = contents.tracks.single().track
        assertThat(track.name).isEqualTo("Thumsee")
        assertThat(track.places.map { it.name }).containsExactly("Far viewpoint")
        assertThat(contents.waypointsOffTrack).isEqualTo(0)
    }

    @Test
    fun enforcesLimitsAndRejectsUnreadableXmlOrExternalEntities() {
        val tinyGpx = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><trkseg><trkpt lat="47.0" lon="12.0"/><trkpt lat="47.1" lon="12.1"/></trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val sizeLimitFail = GpxParser.parseAll(tinyGpx, GpxImportLimits(maxFileSizeBytes = 10))
        assertThat(sizeLimitFail).isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_LARGE))

        val pointLimitFail = GpxParser.parseAll(tinyGpx, GpxImportLimits(maxPointCount = 1))
        assertThat(pointLimitFail).isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_LARGE))

        val malformed = "<gpx><trk>".encodeToByteArray()
        assertThat(GpxParser.parseAll(malformed)).isEqualTo(GpxParseResult.Failure(GpxImportFailure.UNREADABLE))

        val noUsable = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><trkseg><trkpt lat="0.0" lon="0.0"/></trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
        assertThat(GpxParser.parseAll(noUsable)).isEqualTo(GpxParseResult.Failure(GpxImportFailure.NO_USABLE_POINTS))
    }

    @Test
    fun fallsBackToRoutePointsOrWaypointsWhenTrackPointsAreAbsent() {
        val rteGpx = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <rte><name>Planned Trail</name>
                <rtept lat="47.70" lon="12.80"><ele>510</ele></rtept>
                <rtept lat="47.71" lon="12.81"><ele>540</ele></rtept>
              </rte>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val track = (GpxParser.parseSingle(rteGpx) as GpxParseResult.Success).value
        assertThat(track.name).isEqualTo("Planned Trail")
        assertThat(track.route).hasSize(2)
        assertThat(track.places).isEmpty()
    }

    @Test
    fun aPlannedRouteSuppliesItsNameAndLineWhenTheTrackHasOnlyIsolatedPoints() = runTest {
        val planned = """<rte><name>Planned</name><rtept lat="47" lon="11"/><rtept lat="47.01" lon="11"/></rte>"""
        val isolated = listOf(
            segment(point(1)),
            segment(point(1)) + segment(point(2)),
            segment(point(1), """<trkpt lat="0" lon="0"/>""")
        )
        for (segments in isolated) {
            val file = gpx(null, "$planned<trk><name>Stray</name>$segments</trk>").encodeToByteArray()
            val contents = (GpxParser.parseContentsForImport(file, NOW) as GpxParseResult.Success).value
            val result = GpxTrackPicker.pick(contents, "trip.gpx", GpxTrackChooser.EveryTrack, EnglishHikeTitleWords)
            val picked = (result as GpxParseResult.Success).value.tracks.single()

            assertWithMessage(segments).that(picked.title).isEqualTo("Planned")
            assertThat(picked.track.route.map { it.latitude }).containsExactly(47.0, 47.01).inOrder()
        }
    }

    @Test
    fun aLoneTrackPointWithoutARouteIsStillTooShort() = runTest {
        val file = gpx(null, track(point(1))).encodeToByteArray()
        val contents = (GpxParser.parseContentsForImport(file, NOW) as GpxParseResult.Success).value

        val result = GpxTrackPicker.pick(contents, "trip.gpx", GpxTrackChooser.EveryTrack, EnglishHikeTitleWords)

        assertThat(result).isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_SHORT))
    }

    @Test
    fun aTrackWithALineAfterAPauseStillTakesPrecedenceOverAPlannedRoute() {
        val recorded = "<trk><name>Recorded</name>${segment(point(0))}${segment(point(1), point(2))}</trk>"
        val track = parseTracks(gpx(null, route() + recorded)).single()

        assertThat(track.name).isEqualTo("Recorded")
        assertThat(track.route).hasSize(3)
        assertThat(track.route[1].boundary).isEqualTo(RouteBoundary.PAUSED)
    }

    @Test
    fun ignoresForeignNamespaceAndExtensionsSubtreesWithoutCorruptingPointsOrNames() {
        val gpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1"
                 xmlns="http://www.topografix.com/GPX/1/1"
                 xmlns:vendor="https://example.com/vendor/gpx">
              <metadata>
                <name>True Ridge</name>
                <extensions>
                  <name>Vendor Metadata Override</name>
                  <wpt lat="1.0" lon="1.0"><name>Fake Extension Place</name></wpt>
                </extensions>
              </metadata>
              <trk>
                <name>Alpine Ridge</name>
                <extensions>
                  <name>Vendor Track Override</name>
                </extensions>
                <trkseg>
                  <trkpt lat="47.7180" lon="12.8300">
                    <ele>530.0</ele>
                    <extensions>
                      <vendor:trkpt lat="1.0" lon="1.0">
                        <vendor:ele>9999.0</vendor:ele>
                      </vendor:trkpt>
                      <trkpt lat="2.0" lon="2.0"/>
                    </extensions>
                    <time>2026-01-01T08:00:00Z</time>
                  </trkpt>
                  <trkpt lat="47.7190" lon="12.8310">
                    <ele>545.0</ele>
                    <vendor:trkpt lat="3.0" lon="3.0"/>
                    <time>2026-01-01T08:05:00Z</time>
                  </trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val track = (GpxParser.parseSingle(gpx) as GpxParseResult.Success).value
        assertThat(track.name).isEqualTo("Alpine Ridge")
        assertThat(track.places).isEmpty()
        assertThat(track.route).hasSize(2)
        assertThat(track.route[0].latitude).isWithin(1e-6).of(47.7180)
        assertThat(track.route[0].longitude).isWithin(1e-6).of(12.8300)
        assertThat(track.route[0].elevationMeters).isEqualTo(530.0)
        assertThat(track.route[0].timestampEpochMillis).isEqualTo(1_767_254_400_000L)
        assertThat(track.route[1].latitude).isWithin(1e-6).of(47.7190)
        assertThat(track.distanceMeters).isLessThan(200.0)
    }

    @Test
    fun parsesPrefixedGpxNamespaceAndUnnamespacedGpxDocuments() {
        val prefixedGpx = """
            <gpx:gpx version="1.1" xmlns:gpx="http://www.topografix.com/GPX/1/1">
              <gpx:trk>
                <gpx:name>Prefixed Walk</gpx:name>
                <gpx:trkseg>
                  <gpx:trkpt lat="47.71" lon="12.83"><gpx:ele>500</gpx:ele></gpx:trkpt>
                  <gpx:trkpt lat="47.72" lon="12.84"><gpx:ele>520</gpx:ele></gpx:trkpt>
                </gpx:trkseg>
              </gpx:trk>
            </gpx:gpx>
        """.trimIndent().encodeToByteArray()
        val unnamespacedGpx = """
            <gpx version="1.1">
              <trk>
                <name>Plain Walk</name>
                <trkseg>
                  <trkpt lat="47.71" lon="12.83"/>
                  <trkpt lat="47.72" lon="12.84"/>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val prefixedTrack = (GpxParser.parseSingle(prefixedGpx) as GpxParseResult.Success).value
        val plainTrack = (GpxParser.parseSingle(unnamespacedGpx) as GpxParseResult.Success).value
        assertThat(prefixedTrack.name).isEqualTo("Prefixed Walk")
        assertThat(prefixedTrack.route).hasSize(2)
        assertThat(plainTrack.name).isEqualTo("Plain Walk")
        assertThat(plainTrack.route).hasSize(2)
    }

    @Test
    fun aFileIsReadWhateverSpellingOfTheGpxNamespaceItsHeaderHas() {
        val spellings = listOf("http", "https").flatMap { scheme ->
            listOf("1/0", "1/0/", "1/1", "1/1/").map { "$scheme://www.topografix.com/GPX/$it" }
        }
        // The last is an exporter's own, which iOS reads too: the root says what the file's elements are in.
        for (namespace in spellings + "urn:exporter:gpx") {
            for ((attribute, prefix) in listOf("xmlns" to "", "xmlns:g" to "g:")) {
                val file = "$attribute=$namespace"
                val track = parseTracks(gpxAmongVendorElements("$attribute=\"$namespace\"", prefix)).single()

                assertWithMessage(file).that(track.name).isEqualTo("Ridge")
                assertWithMessage(file).that(track.route.map { it.latitude to it.elevationMeters })
                    .containsExactly(47.6300 to 500.0, 47.6310 to 510.0).inOrder()
                assertWithMessage(file).that(track.places.map { it.name }).containsExactly("Hut")
            }
        }
    }

    @Test
    fun aFileWithoutANamespaceReadsItsOwnElementsAndNotAVendors() {
        val track = parseTracks(gpxAmongVendorElements(namespace = "", prefix = "")).single()

        assertThat(track.name).isEqualTo("Ridge")
        assertThat(track.route.map { it.latitude }).containsExactly(47.6300, 47.6310).inOrder()
        assertThat(track.places.map { it.name }).containsExactly("Hut")
    }

    @Test
    fun aFileWithItsOwnNamespaceReadsNoElementOfAnotherNorOfNone() {
        for (stray in listOf("", "http://www.topografix.com/GPX/1/1")) {
            val file = """<gpx version="1.1" xmlns="https://www.topografix.com/GPX/1/1/"><trk>
                <name>Ridge</name><name xmlns="$stray">Not the name</name>
                <trkseg><trkpt lat="47.6300" lon="12.8600"/><trkpt xmlns="$stray" lat="47.6305" lon="12.8600"/>
                <trkpt lat="47.6310" lon="12.8600"/></trkseg></trk></gpx>"""

            val track = parseTracks(file).single()

            assertWithMessage(stray).that(track.name).isEqualTo("Ridge")
            assertWithMessage(stray).that(track.route.map { it.latitude }).containsExactly(47.6300, 47.6310).inOrder()
        }
    }

    @Test
    fun aTrackLeftWithoutTheNamespaceOfItsStandardRootIsStillRead() {
        val track = """<trk xmlns=""><name>Ridge</name><trkseg><trkpt lat="47.6300" lon="12.8600"/>
            <trkpt lat="47.6310" lon="12.8600"/></trkseg></trk>"""

        val read = parseTracks("""<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">$track</gpx>""").single()

        assertThat(read.name).isEqualTo("Ridge")
        assertThat(read.route).hasSize(2)
    }

    @Test
    fun parsesOsmLinkHrefOnWaypointsAndLeavesNonOsmLinksHikersOwn() {
        val gpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="47.7185" lon="12.8318">
                <name>Boathouse</name>
                <desc>Rowing boats in summer</desc>
                <sym>Shelter</sym>
              </wpt>
              <wpt lat="47.7210" lon="12.8300">
                <name>Thumsee Spring</name>
                <sym>Water</sym>
                <link href="https://www.openstreetmap.org/node/123456"/>
              </wpt>
              <trk>
                <name>Thumsee Loop</name>
                <trkseg>
                  <trkpt lat="47.7184" lon="12.8317"/>
                  <trkpt lat="47.7215" lon="12.8295"/>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val track = (GpxParser.parseSingle(gpx) as GpxParseResult.Success).value
        assertThat(track.places).hasSize(2)

        val boathouse = track.places.first { it.name == "Boathouse" }
        assertThat(boathouse.osm).isNull()
        assertThat(boathouse.symbol).isEqualTo("Shelter")
        assertThat(boathouse.note).isEqualTo("Rowing boats in summer")

        val spring = track.places.first { it.name == "Thumsee Spring" }
        assertThat(spring.osm?.elementType).isEqualTo("node")
        assertThat(spring.osm?.elementId).isEqualTo(123456L)
        assertThat(spring.symbol).isEqualTo("Water")
    }

    @Test
    fun preservesFirstRecognizedOsmLinkWhenWaypointHasMultipleLinks() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikes" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="47.724008" lon="12.829098">
                <name>Lakeshore Hut</name>
                <sym>Shelter</sym>
                <link href="https://lakeshore-hut.example.org" />
                <link href="https://www.openstreetmap.org/way/9100002" />
                <link href="https://www.openstreetmap.org/node/9999999" />
              </wpt>
              <trk>
                <name>Multi-Link Loop</name>
                <trkseg>
                  <trkpt lat="47.7184" lon="12.8317" />
                  <trkpt lat="47.7240" lon="12.8291" />
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()

        val track = (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value
        val hut = track.places.single()
        assertThat(hut.name).isEqualTo("Lakeshore Hut")
        assertThat(hut.osm?.elementType).isEqualTo("way")
        assertThat(hut.osm?.elementId).isEqualTo(9_100_002L)
    }

    @Test
    fun readsArchiveLinkAndCreditOffPhotoWaypointsAndCapsThemApartFromPlaces() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikes" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="47.7185" lon="12.8318">
                <time>2026-01-01T08:01:00Z</time>
                <name>Photo</name>
                <desc>Photo by Bavarian Hiker · CC BY-SA 4.0</desc>
                <link href="Photos/photo-1.jpeg"/>
                <link href="https://commons.wikimedia.org/wiki/File:Thumsee.jpg"/>
                <sym>Photo</sym>
              </wpt>
              <wpt lat="47.7188" lon="12.8312">
                <time>2026-01-01T08:02:00Z</time>
                <name>Photo</name>
                <link href="https://example.org/elsewhere.jpeg"/>
                <sym>Photo</sym>
              </wpt>
              <wpt lat="47.7186" lon="12.8319"><name>Trailhead</name></wpt>
              <wpt lat="47.7187" lon="12.8320"><name>Bench</name></wpt>
              <trk>
                <trkseg>
                  <trkpt lat="47.7184" lon="12.8317"><time>2026-01-01T08:00:00Z</time></trkpt>
                  <trkpt lat="47.7192" lon="12.8308"><time>2026-01-01T08:05:00Z</time></trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val limits = GpxImportLimits(maxPlaces = 1, maxPhotos = 2)
        val track = (GpxParser.parseSingle(xml, limits) as GpxParseResult.Success).value

        assertThat(track.places.map { it.name }).containsExactly("Trailhead")
        assertThat(track.photos).hasSize(2)
        val credited = track.photos[0]
        assertThat(credited.archiveHref).isEqualTo("Photos/photo-1.jpeg")
        assertThat(credited.authorName).isEqualTo("Bavarian Hiker")
        assertThat(credited.licenseName).isEqualTo("CC BY-SA 4.0")
        assertThat(credited.sourceUrl).isEqualTo("https://commons.wikimedia.org/wiki/File:Thumsee.jpg")
        val plain = track.photos[1]
        assertThat(plain.archiveHref).isNull()
        assertThat(plain.licenseName).isNull()
    }

    /** A route and an unnamed track have no name of their own, so the file's is all there is. */
    @Test
    fun aGpx10FilesWordsAreReadFromUnderItsRoot() {
        for (line in listOf(route(), track(point(0), point(1)))) {
            val parsed = parseTracks(gpx10(ROOT_WORDS + line)).single()

            assertThat(wordsOf(parsed)).containsExactly("Lake loop", "Around the lake", "Jane", "lake, loop").inOrder()
            assertThat(parsed.startTimeEpochMillis).isEqualTo(millis("2009-05-01T08:00:00Z"))
        }
    }

    @Test
    fun aGpx10TracksOwnWordsAndTimeComeBeforeTheFiles() {
        val ridge = "<trk><name>Ridge</name><desc>Along the top</desc>" +
            segment(point(0, "2009-04-30T10:00:00Z"), point(1)) + "</trk>"
        val alone = parseTracks(gpx10(ROOT_WORDS + ridge)).single()
        val (first, unnamed) = parseTracks(gpx10(ROOT_WORDS + ridge + track(point(20), point(21))))

        for (track in listOf(alone, first)) {
            assertThat(wordsOf(track)).containsExactly("Ridge", "Along the top", "Jane", "lake, loop").inOrder()
            assertThat(track.startTimeEpochMillis).isEqualTo(millis("2009-04-30T10:00:00Z"))
        }
        // The file's name and time are not any one track's.
        assertThat(wordsOf(unnamed)).containsExactly(null, null, "Jane", "lake, loop").inOrder()
        assertThat(unnamed.startTimeEpochMillis).isNull()
    }

    @Test
    fun aFileWithMetadataIsReadFromItAloneWhereverItStandsAndWhateverItLeavesOut() {
        val some = "<metadata><name>Summit</name><author><name>Ann</name></author></metadata>"
        for ((metadata, words) in listOf(some to listOf("Summit", null, "Ann", null), "<metadata/>" to NO_WORDS)) {
            for (head in listOf(metadata + ROOT_WORDS, ROOT_WORDS + metadata)) {
                val parsed = parseTracks(gpx(fileTime = null, head + route())).single()

                assertWithMessage(head).that(wordsOf(parsed)).isEqualTo(words)
                assertWithMessage(head).that(parsed.startTimeEpochMillis).isNull()
            }
        }
    }

    @Test
    fun wordsInsideAnotherElementOrOfAnotherNamespaceAreNotTheFiles() {
        val vendors = ROOT_WORDS.replace("</", "</v:").replace(Regex("<(?!/)"), "<v:")
        val others = """<wpt lat="47.6305" lon="12.8600">$ROOT_WORDS</wpt><extensions>$ROOT_WORDS</extensions>
            $vendors<v:metadata>$ROOT_WORDS</v:metadata>"""
        val without = parseTracks(gpx10(others + route())).single()
        val with = parseTracks(gpx10(ROOT_WORDS.replace("Lake", "Hill") + others + route())).single()

        assertThat(wordsOf(without)).isEqualTo(NO_WORDS)
        assertThat(without.startTimeEpochMillis).isNull()
        assertThat(wordsOf(with)).containsExactly("Hill loop", "Around the lake", "Jane", "lake, loop").inOrder()
    }

    @Test
    fun aGpx10FilesWordsAreBounded() {
        val long = "x".repeat(5_000)
        val words = listOf("desc", "author", "keywords").joinToString("") { "<$it>$long</$it>" }

        val parsed = parseTracks(gpx10(words + route())).single()

        assertThat(wordsOf(parsed).map { it?.length }).containsExactly(null, 4_096, 64, 256).inOrder()
    }

    /** A New Year's Eve walk in a file written in June, alone and beside another track. */
    @Test
    fun aTimedTrackIsDatedByItsOwnFirstTimeAndNotByTheFilesTime() {
        val walk = track(point(0), point(1, "2025-12-31T10:00:00Z"), point(2, "2025-12-31T11:00:00Z"))
        val alone = parseTracks(gpx(fileTime = "2026-06-15T09:00:00Z", walk)).single()
        val besideAnother = parseTracks(
            gpx(
                fileTime = "2026-06-15T09:00:00Z",
                walk + track(point(10, "2026-01-01T10:00:00Z"), point(11, "2026-01-01T11:00:00Z"))
            )
        )

        assertThat(alone.startTimeEpochMillis).isEqualTo(millis("2025-12-31T10:00:00Z"))
        assertThat(besideAnother.map { it.startTimeEpochMillis })
            .containsExactly(millis("2025-12-31T10:00:00Z"), millis("2026-01-01T10:00:00Z")).inOrder()
    }

    @Test
    fun aTrackOrRouteWithNoTimeOfItsOwnIsDatedByTheFilesTime() {
        for (line in listOf(track(point(0), point(1)), route())) {
            for (file in gpxOfBothVersions(fileTime = "2026-06-01T10:00:00.250+02:00", line)) {
                val parsed = parseTracks(file).single()

                assertWithMessage(file).that(parsed.route.map { it.timestampEpochMillis }).containsExactly(null, null)
                assertWithMessage(file).that(parsed.startTimeEpochMillis).isEqualTo(millis("2026-06-01T08:00:00.250Z"))
            }
        }
    }

    @Test
    fun aPlaceholderFirstOrLastIsReadAsMissingAndItsPointIsKept() {
        for (placeholder in PLACEHOLDERS) {
            val parsed = parseTracks(
                gpx(
                    fileTime = placeholder,
                    track(
                        point(0, placeholder),
                        point(1, "2026-06-01T08:06:00Z"),
                        point(2, "2026-06-01T08:07:00Z"),
                        point(3, placeholder)
                    )
                )
            ).single()

            assertWithMessage(placeholder).that(parsed.route.map { it.timestampEpochMillis })
                .containsExactly(null, millis("2026-06-01T08:06:00Z"), millis("2026-06-01T08:07:00Z"), null).inOrder()
            assertWithMessage(placeholder).that(parsed.startTimeEpochMillis).isEqualTo(millis("2026-06-01T08:06:00Z"))
            val stats = HikeRouteStatistics.from(parsed.distanceMeters, parsed.route)
            assertWithMessage(placeholder).that(stats.startEpochMillis).isEqualTo(parsed.startTimeEpochMillis)
            assertWithMessage(placeholder).that(stats.durationSeconds).isEqualTo(60.0)
        }
    }

    @Test
    fun aFileOfNothingButPlaceholdersHasNoDate() {
        for (placeholder in PLACEHOLDERS) {
            val line = track(point(0, placeholder), point(1, placeholder))
            for (file in gpxOfBothVersions(fileTime = placeholder, line)) {
                val parsed = parseTracks(file).single()

                assertThat(parsed.route).hasSize(2)
                assertWithMessage(file).that(parsed.startTimeEpochMillis).isNull()
                assertThat(HikeRouteStatistics.from(parsed.distanceMeters, parsed.route).durationSeconds).isNull()
            }
        }
    }

    /** Ten minutes at a steady pace with a five-minute pause in the middle. */
    @Test
    fun placeholdersAmongTheTimesMakeNoJumpAndNoFalseSpeed() {
        val start = Instant.parse("2026-06-01T08:00:00Z")
        fun line(placeholder: String?): String {
            fun segment(indices: IntRange, pausedSeconds: Long) = indices.map { index ->
                val time = start.plusSeconds(index * SECONDS_PER_POINT + pausedSeconds).toString()
                point(index, if (index in LOST_TIMES && placeholder != null) placeholder else time)
            }.toTypedArray()
            return "<trk>${segment(*segment(0..30, 0L))}${segment(*segment(31..60, 300L))}</trk>"
        }

        val whole = parseTracks(gpx(fileTime = null, line(placeholder = null))).single()
        val expected = HikeRouteStatistics.from(whole.distanceMeters, whole.route)
        // The last timed point before the pause is 29, and the next segment's first is 32.
        val timedMeters = RouteGeometry.routeLengthMeters(whole.route.take(30)) +
            RouteGeometry.routeLengthMeters(whole.route.drop(32))
        for (placeholder in PLACEHOLDERS) {
            val parsed = parseTracks(gpx(fileTime = null, line(placeholder))).single()
            val stats = HikeRouteStatistics.from(parsed.distanceMeters, parsed.route)

            assertThat(parsed.route.count { it.timestampEpochMillis == null }).isEqualTo(LOST_TIMES.size)
            assertThat(parsed.route.indices.filter { parsed.route[it].isPauseBoundary }).containsExactly(31)
            assertThat(parsed.startTimeEpochMillis).isEqualTo(start.toEpochMilli())
            assertThat(stats.durationSeconds).isEqualTo(900.0)
            // Nothing says how long the last leg before the pause and the first after it took.
            assertThat(stats.movingDurationSeconds)
                .isEqualTo(expected.movingDurationSeconds!! - 2 * SECONDS_PER_POINT)
            assertThat(parsed.distanceMeters).isWithin(0.01).of(whole.distanceMeters)
            assertThat(stats.averageSpeedMps).isWithin(0.001).of(timedMeters / 900.0)
            assertThat(stats.movingAverageSpeedMps).isWithin(0.001).of(expected.movingAverageSpeedMps!!)
            assertThat(stats.maxSpeedMps).isWithin(0.01).of(expected.maxSpeedMps!!)
        }
    }

    @Test
    fun aTimeIsStillToComeByTheCallersClock() {
        val now = Instant.ofEpochMilli(NOW)
        val lastAccepted = now.plusSeconds(86_400)
        val line = track(point(0, lastAccepted.toString()), point(1, lastAccepted.plusMillis(1).toString()))
        val parsed = parseTracks(gpx(fileTime = null, line)).single()

        assertThat(parsed.route.map { it.timestampEpochMillis })
            .containsExactly(lastAccepted.toEpochMilli(), null).inOrder()
    }

    /** A place never used its time. A photo keeps where it was taken, and only its false time goes. */
    @Test
    fun aWaypointWithAPlaceholderTimeIsKeptWithoutIt() {
        for (placeholder in PLACEHOLDERS) {
            val time = "<time>$placeholder</time>"
            val waypoints = """
                <wpt lat="47.6310" lon="12.8600">$time<name>Hut</name></wpt>
                <wpt lat="47.6311" lon="12.8600">$time<name>Photo</name><sym>Water</sym></wpt>
                <wpt lat="47.6312" lon="12.8600">
                  $time<name>Photo</name><desc>Photo by Bavarian Hiker · CC BY-SA 4.0</desc>
                  <link href="Photos/photo-1.jpeg"/><sym>Photo</sym>
                </wpt>
            """.trimIndent()
            val line = track(point(0, "2026-06-01T08:06:00Z"), point(5, "2026-06-01T08:07:00Z"))
            val parsed = parseTracks(gpx(fileTime = null, waypoints + line)).single()

            assertThat(parsed.places.map { it.name }).containsExactly("Hut", "Photo").inOrder()
            val photo = parsed.photos.single()
            assertThat(photo.capturedAtEpochMillis).isNull()
            assertThat(photo.coordinate).isEqualTo(GeoCoordinate(47.6312, 12.8600))
            assertThat(photo.authorName to photo.licenseName).isEqualTo("Bavarian Hiker" to "CC BY-SA 4.0")
            assertThat(photo.archiveHref).isEqualTo("Photos/photo-1.jpeg")
        }
    }

    private fun parseTracks(gpx: String): List<GpxTrack> =
        (GpxParser.parseAll(gpx.encodeToByteArray(), nowEpochMillis = NOW) as GpxParseResult.Success).value

    private fun gpx(fileTime: String?, body: String): String {
        val metadata = fileTime?.let { "<metadata><time>$it</time></metadata>" }.orEmpty()
        return """<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">$metadata$body</gpx>"""
    }

    /** GPX 1.0, whose words for the file are children of the root. */
    private fun gpx10(body: String): String =
        """<gpx version="1.0" xmlns="http://www.topografix.com/GPX/1/0" xmlns:v="https://example.com/v">$body</gpx>"""

    private fun gpxOfBothVersions(fileTime: String, body: String): List<String> =
        listOf(gpx(fileTime, body), gpx10("<time>$fileTime</time>$body"))

    private fun wordsOf(track: GpxTrack): List<String?> =
        listOf(track.name, track.trackDescription, track.author, track.keywords)

    /**
     * A file whose own elements are named with [prefix], among elements of other namespaces that carry
     * GPX's names: a Garmin one, one of Topografix's extensions, and one whose spelling only starts like GPX's.
     */
    private fun gpxAmongVendorElements(namespace: String, prefix: String): String {
        val vendors = listOf(
            "garmin" to "http://www.garmin.com/xmlschemas/GpxExtensions/v3",
            "style" to "http://www.topografix.com/GPX/gpx_style/0/2",
            "later" to "https://www.topografix.com/GPX/1/1/extra"
        )
        fun fromVendors(element: (String) -> String) = vendors.joinToString("") { (vendor, _) -> element(vendor) }
        val declared = vendors.joinToString(" ") { (vendor, uri) -> "xmlns:$vendor=\"$uri\"" }
        val place = fromVendors { """<$it:wpt lat="47.6305" lon="12.8600"><$it:name>Ad</$it:name></$it:wpt>""" }
        val words = fromVendors { "<$it:name>Not the name</$it:name>" }
        val points = fromVendors { """<$it:trkpt lat="47.6305" lon="12.8600"/>""" }
        val heights = fromVendors { "<$it:ele>9999</$it:ele>" }
        val line = """<PREtrkseg>
            <PREtrkpt lat="47.6300" lon="12.8600"><PREele>500</PREele>$heights</PREtrkpt>$points
            <PREtrkpt lat="47.6310" lon="12.8600"><PREele>510</PREele></PREtrkpt>
        </PREtrkseg>"""
        val tracks = fromVendors { "<$it:trk><$it:name>Ad</$it:name>$line</$it:trk>" }
        return """<PREgpx version="1.1" $namespace $declared>
            <PREwpt lat="47.6305" lon="12.8600"><PREname>Hut</PREname>$words</PREwpt>$place
            $tracks<PREtrk><PREname>Ridge</PREname>$words$line</PREtrk>
        </PREgpx>""".replace("PRE", prefix)
    }

    private fun track(vararg points: String): String = "<trk>${segment(*points)}</trk>"

    private fun route(): String = "<rte>${point(0)}${point(1)}</rte>".replace("trkpt", "rtept")

    private fun segment(vararg points: String): String = "<trkseg>${points.joinToString("")}</trkseg>"

    /** The [index]th point of a line due north, about 11 m from the one before it. */
    private fun point(index: Int, time: String? = null): String {
        val written = time?.let { "<time>$it</time>" }.orEmpty()
        return """<trkpt lat="${47.6300 + index * 0.0001}" lon="12.8600">$written</trkpt>"""
    }

    private fun millis(time: String): Long = Instant.parse(time).toEpochMilli()

    private companion object {
        val NOW: Long = Instant.parse("2026-12-01T12:00:00Z").toEpochMilli()
        const val SECONDS_PER_POINT = 10L

        /** A lone one, a run, the last before the pause, and the first after it. */
        val LOST_TIMES = setOf(4, 15, 16, 17, 30, 31)
        val PLACEHOLDERS =
            listOf("0001-01-01T00:00:00Z", "1970-01-01T00:00:00Z", "1989-12-31T00:00:00Z", "9999-01-01T00:00:00Z")

        val NO_WORDS = listOf<String?>(null, null, null, null)

        /** All that GPX 1.0 lets a file say of itself, in the schema's order. */
        const val ROOT_WORDS = "<name>Lake loop</name><desc>Around the lake</desc><author>Jane</author>" +
            "<email>jane@example.com</email><url>https://example.com</url><urlname>Not the name</urlname>" +
            "<time>2009-05-01T08:00:00Z</time><keywords>lake, loop</keywords>"

        /** Three days of a trip, a track each; the second is unnamed. A hut and a spring lie on days one and three. */
        val THREE_DAY_TRIP = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikesTests" xmlns="http://www.topografix.com/GPX/1/1">
              <metadata><name>Alps Week</name><time>2026-07-01T06:00:00Z</time></metadata>
              <wpt lat="47.6310" lon="12.8600"><name>Hut</name></wpt>
              <wpt lat="47.8010" lon="12.9000"><name>Spring</name></wpt>
              <wpt lat="46.0000" lon="10.0000"><name>Far viewpoint</name></wpt>
              <trk><name>Day 1</name><desc>Up to the hut</desc><trkseg>
                <trkpt lat="47.6300" lon="12.8600"><time>2026-07-01T07:00:00Z</time></trkpt>
                <trkpt lat="47.6320" lon="12.8600"><time>2026-07-01T08:00:00Z</time></trkpt>
              </trkseg></trk>
              <trk><trkseg>
                <trkpt lat="47.7000" lon="12.8800"><time>2026-07-02T07:00:00Z</time></trkpt>
                <trkpt lat="47.7020" lon="12.8800"><time>2026-07-02T08:00:00Z</time></trkpt>
              </trkseg></trk>
              <trk><name>Day 3</name><trkseg>
                <trkpt lat="47.8000" lon="12.9000"><time>2026-07-03T07:00:00Z</time></trkpt>
                <trkpt lat="47.8020" lon="12.9000"><time>2026-07-03T08:00:00Z</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
    }
}
