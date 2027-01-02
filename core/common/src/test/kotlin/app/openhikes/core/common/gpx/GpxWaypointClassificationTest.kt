package app.openhikes.core.common.gpx

import app.openhikes.core.common.photos.HikeArchiveReader
import app.openhikes.core.common.photos.writeHikeArchive
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.parseSingle
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Telling a place from a photo marker among a file's `<wpt>`s (#191), its kind, and whether it has a name (#727). */
class GpxWaypointClassificationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun exportedSpringNamedPhotoComesBackAsAPlaceBesideARealPhoto() {
        val track = parse(GpxExporter.exportXml(springHike()))

        val spring = track.places.single()
        assertThat(spring.name).isEqualTo("Photo")
        assertThat(spring.symbol).isEqualTo("Water")
        assertThat(spring.note).isEqualTo("Beside the hut")
        assertThat(spring.coordinate).isEqualTo(GeoCoordinate(47.7187, 12.8321))
        assertThat(spring.elevationMeters).isEqualTo(812.5)
        assertThat(spring.osm?.elementKey).isEqualTo("node/4242")
        val photo = track.photos.single()
        assertThat(photo.capturedAtEpochMillis).isEqualTo(START + 60_000L)
        assertThat(photo.coordinate).isEqualTo(GeoCoordinate(47.7185, 12.8318))
    }

    @Test
    fun aPlaceSymbolWinsOverThePhotoNameEvenOnATimedWaypointInAnyCase() {
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>PHOTO</name><sym>wAtEr</sym>"""),
                wpt(47.7187, """$TIMED<name>photo</name><sym> Summit </sym>""")
            )
        )

        assertThat(track.places.map { it.name }).containsExactly("PHOTO", "photo").inOrder()
        assertThat(track.places.map { it.symbol }).containsExactly("Water", "Summit").inOrder()
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun thePhotoSymbolBesideATimeIsAPhotoWhateverTheName() {
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>Summit cross</name><sym>photo</sym>"""),
                wpt(47.7187, """$TIMED<sym> PHOTO </sym>"""),
                wpt(47.7188, """<time>1970-01-01T00:00:00Z</time><name>Hut</name><sym>Photo</sym>""")
            )
        )

        assertThat(track.photos).hasSize(3)
        assertThat(track.places).isEmpty()
    }

    @Test
    fun thePhotoSymbolWithoutATimeIsAPlaceThatDropsTheSymbol() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<name>Eagle Rock</name><desc>Best at dusk</desc><sym>Photo</sym>"""),
                wpt(47.7187, """<time></time><name>Photo</name><sym> PHOTO </sym>"""),
                wpt(47.7188, """<time>last summer</time><name>Old bridge</name><sym>Photo</sym>""")
            )
        )

        assertThat(track.places.map { Triple(it.name, it.symbol, it.note) })
            .containsExactly(
                Triple("Eagle Rock", null, "Best at dusk"),
                Triple("Photo", null, ""),
                Triple("Old bridge", null, "")
            ).inOrder()
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun placesAndPhotosStayWhatTheyAreThroughRepeatedExportsAndImports() {
        val imported = parse(
            waypoints(
                wpt(47.7186, """<name>Photo</name><cmt>Best at dusk</cmt><sym>Photo</sym>"""),
                wpt(47.7187, """$TIMED<name>Photo</name><desc>Photo by Ada</desc><sym>Photo</sym>""")
            )
        )
        var track = imported

        repeat(2) {
            val hike = springHike()
            val places = track.places.mapIndexed { index, place ->
                TrailPoint(
                    id = "place-$index",
                    hikeId = hike.id,
                    coordinate = place.coordinate,
                    name = place.name,
                    symbol = place.symbol,
                    note = place.note
                )
            }
            val photos = track.photos.mapIndexed { index, photo ->
                HikePhoto(
                    id = "photo-$index",
                    hikeId = hike.id,
                    capturedAtEpochMillis = checkNotNull(photo.capturedAtEpochMillis),
                    coordinate = photo.coordinate,
                    importedAuthorName = photo.authorName
                )
            }
            track = parse(GpxExporter.exportXml(hike.copy(places = places, photos = photos)))
        }

        assertThat(imported.places).hasSize(1)
        assertThat(imported.photos).hasSize(1)
        assertThat(track.places).isEqualTo(imported.places)
        assertThat(track.photos).isEqualTo(imported.photos)
    }

    @Test
    fun anUntimedPhotoSymbolOnNoTrackIsCountedAmongTheWaypointsLeftOut() {
        fun line(latitude: Double) = "<trk><trkseg><trkpt lat=\"$latitude\" lon=\"12.8320\"/>" +
            "<trkpt lat=\"${latitude + 0.01}\" lon=\"12.8320\"/></trkseg></trk>"
        val file = "<gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            wpt(47.605, "<name>On the first</name><sym>Photo</sym>") +
            wpt(46.0, "<name>On neither</name><sym>Photo</sym>") +
            line(47.60) + line(47.80) + "</gpx>"

        val contents = (GpxParser.parseContents(file.encodeToByteArray()) as GpxParseResult.Success).value

        assertThat(contents.tracks.map { fileTrack -> fileTrack.track.places.map { it.name } })
            .containsExactly(listOf("On the first"), emptyList<String>()).inOrder()
        assertThat(contents.waypointsOffTrack).isEqualTo(1)
    }

    @Test
    fun aPlacesCommentIsItsNoteOnlyWithoutADescription() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<name>Spring</name><cmt>Dry in August</cmt>"""),
                wpt(47.7187, """<name>Hut</name><cmt>Dry in August</cmt><desc> </desc>"""),
                wpt(47.7188, """<name>Ford</name><cmt>WPT 3</cmt><desc>Knee deep</desc>""")
            )
        )

        assertThat(track.places.map { it.note })
            .containsExactly("Dry in August", "Dry in August", "Knee deep").inOrder()
    }

    @Test
    fun aTimedPhotoNameIsAPhotoWhenAnotherReaderDroppedOrReplacedTheSymbol() {
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>Photo</name>"""),
                wpt(47.7187, """$TIMED<name> photo </name><sym>Scenic Area</sym>"""),
                wpt(47.7188, """$TIMED<name>Photo</name><sym></sym>""")
            )
        )

        assertThat(track.photos).hasSize(3)
        assertThat(track.places).isEmpty()
    }

    /** The false time is dropped, but the file still gave one, which is what tells a photo from a place. */
    @Test
    fun aPhotoNameBesideAPlaceholderTimeIsStillAPhoto() {
        val placeholder = "<time>1970-01-01T00:00:00Z</time>"
        val track = parse(
            waypoints(
                wpt(47.7186, "$placeholder<name>Photo</name><link href=\"Photos/photo-1.jpeg\"/>"),
                wpt(47.7187, "$placeholder<name>Photo</name><sym>Scenic Area</sym>"),
                wpt(47.7188, "$placeholder<name>Photo</name><sym>Water</sym>"),
                wpt(47.7189, "$placeholder<name>Hut</name>")
            )
        )

        assertThat(track.photos.map { it.archiveHref to it.capturedAtEpochMillis })
            .containsExactly("Photos/photo-1.jpeg" to null, null to null).inOrder()
        assertThat(track.places.map { it.name }).containsExactly("Photo", "Hut").inOrder()
    }

    @Test
    fun aPhotoNameWithoutATimeIsAPlace() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<ele>640</ele><name>Photo</name><desc>Best view</desc>"""),
                wpt(47.7187, """<name>PHOTO</name><sym>Scenic Area</sym>""")
            )
        )

        assertThat(track.places.map { it.name }).containsExactly("Photo", "PHOTO").inOrder()
        assertThat(track.places[0].note).isEqualTo("Best view")
        assertThat(track.places[0].elevationMeters).isEqualTo(640.0)
        assertThat(track.places[1].symbol).isEqualTo("Scenic Area")
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun anotherLanguagesWordForPhotoIsAPlaceKeepingItsNameAndNote() {
        val decomposedHungarian = "Fot\u006F\u0301"
        val track = parse(
            waypoints(
                wpt(47.7186, """$TIMED<name>Foto</name><desc>Wasserfall</desc>"""),
                wpt(47.7187, """$TIMED<name>$decomposedHungarian</name>"""),
                wpt(47.7188, """$TIMED<name>Фото</name><sym>Camera</sym>"""),
                wpt(47.7189, """$TIMED<name>Fotostopp</name>""")
            )
        )

        assertThat(track.places.map { it.name })
            .containsExactly("Foto", decomposedHungarian, "Фото", "Fotostopp").inOrder()
        assertThat(track.places[0].note).isEqualTo("Wasserfall")
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun timedPlacesFromOtherAppsStayPlacesWhateverTheirSymbol() {
        val track = parse(
            waypoints(
                wpt(
                    47.7186,
                    "$TIMED<name>Quelle</name><cmt>Trinkwasser</cmt><desc>Trinkwasser</desc>" +
                        "<sym>Flag, Blue</sym><extensions><gpxx:WaypointExtension/></extensions>"
                ),
                wpt(
                    47.7187,
                    "$TIMED<name>Bild</name><desc>Aussicht</desc><type>Viewpoint</type>" +
                        "<extensions><osmand:icon>special_photo_camera</osmand:icon></extensions>"
                ),
                wpt(47.7188, """$TIMED<name>Hut</name><sym>Lodging</sym>"""),
                wpt(47.7189, """$TIMED<name>Spring</name><sym></sym>"""),
                wpt(47.7190, """<name>Photo stop</name>""")
            )
        )

        assertThat(track.places.map { it.name to it.note }).containsExactly(
            "Quelle" to "Trinkwasser",
            "Bild" to "Aussicht",
            "Hut" to "",
            "Spring" to "",
            "Photo stop" to ""
        ).inOrder()
        assertThat(track.photos).isEmpty()
    }

    @Test
    fun aKindIsKeptInItsOwnSpellingHoweverTheFileWritesIt() {
        val written = TrailPlaceSymbol.entries.flatMap { kind ->
            listOf(kind.rawValue, kind.rawValue.lowercase(), " ${kind.rawValue.uppercase()} ").map { kind to it }
        }

        val track = parse(waypoints(*written.map { (_, sym) -> wpt(47.7186, "<sym>$sym</sym>") }.toTypedArray()))

        assertThat(track.places.map { it.symbol }).isEqualTo(written.map { (kind, _) -> kind.rawValue })
    }

    @Test
    fun aNameThatOnlyRepeatsTheKindIsNoName() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<name>Water</name><sym>Water</sym><desc>Cold all summer</desc>"""),
                wpt(47.7187, """<name>Summit</name><sym>SUMMIT</sym>"""),
                wpt(47.7188, """$TIMED<name> camp </name><sym>Camp</sym>""")
            )
        )

        assertThat(track.places.map { it.name to it.symbol })
            .containsExactly("" to "Water", "" to "Summit", "" to "Camp").inOrder()
        assertThat(track.places[0].note).isEqualTo("Cold all summer")
    }

    @Test
    fun aNameThatSaysMoreThanTheKindStays() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<name>Water tank</name><sym>Water</sym>"""),
                wpt(47.7187, """<name>Water</name><sym>Caution</sym>"""),
                wpt(47.7188, """<name>Water</name>"""),
                wpt(47.7189, """<name>Place</name><sym>Viewpoint</sym>"""),
                wpt(47.7190, """<name>Wasser</name><sym>Water</sym>""")
            )
        )

        assertThat(track.places.map { it.name })
            .containsExactly("Water tank", "Water", "Water", "Place", "Wasser").inOrder()
    }

    @Test
    fun theWordForAPlaceWithNeitherNameNorKindIsNoName() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<name>Place</name><desc>Best view</desc>"""),
                wpt(47.7187, """<name> Place </name><sym></sym>"""),
                wpt(47.7188, """<name>place</name>"""),
                wpt(47.7189, """<name>Place de la Bastille</name>""")
            )
        )

        assertThat(track.places.map { it.name })
            .containsExactly("", "", "place", "Place de la Bastille").inOrder()
        assertThat(track.places.map { it.symbol }.toSet()).containsExactly(null)
        assertThat(track.places[0].note).isEqualTo("Best view")
    }

    /** Such a symbol shows as a plain pin, so without the name nothing would say what the place is. */
    @Test
    fun aNameThatRepeatsAnotherAppsSymbolStaysAndSoDoesTheSymbol() {
        val track = parse(
            waypoints(
                wpt(47.7186, """<name>Waterfall</name><sym>Waterfall</sym>"""),
                wpt(47.7187, """<name>Flag, Blue</name><sym> Flag, Blue </sym>"""),
                wpt(47.7188, """<name>Place</name><sym>flag, blue</sym>""")
            )
        )

        assertThat(track.places.map { it.name to it.symbol }).containsExactly(
            "Waterfall" to "Waterfall",
            "Flag, Blue" to "Flag, Blue",
            "Place" to "flag, blue"
        ).inOrder()
    }

    @Test
    fun placesWithoutANameAreNamedForOtherAppsAndComeBackWithoutOne() {
        val hikeId = HikeId("unnamed-places")
        val osm = TrailPlaceOsm(elementType = "node", elementId = 4242L)
        val unnamed = (TrailPlaceSymbol.entries.map { it.rawValue } + null).mapIndexed { index, symbol ->
            TrailPoint(
                id = "place-$index",
                hikeId = hikeId,
                coordinate = GeoCoordinate(47.7181 + index * 0.0001, 12.8320),
                symbol = symbol,
                note = if (index % 2 == 0) "Note $index" else "",
                osm = osm.takeIf { index == 0 }
            )
        }
        // As an import of `<sym>water</sym>` used to be stored.
        val misspelled = unnamed.first().copy(id = "misspelled", symbol = "water", osm = null)
        val hike = springHike().copy(id = hikeId, places = unnamed + misspelled)

        val xml = GpxExporter.exportXml(hike)
        val track = parse(xml)

        assertThat(xml).contains("<name>Water</name>")
        assertThat(xml).contains("<name>Place</name>")
        assertThat(track.places.map { it.name }.toSet()).containsExactly("")
        assertThat(track.places.map { it.symbol }).isEqualTo(unnamed.map { it.symbol } + "Water")
        assertThat(track.places.map { it.note }).isEqualTo(hike.places.map { it.note })
        assertThat(track.places.first().osm).isEqualTo(osm)
        assertThat(track.photos).hasSize(1)
    }

    @Test
    fun aSharedHikeZipKeepsAPlaceWithoutANameWithoutOne() {
        val hike = springHike()
        val archive = writeHikeArchive(
            hike = hike.copy(places = hike.places.map { it.copy(name = "") }),
            readPhotoBytes = { JPEG }
        )
        val read = HikeArchiveReader.read(ByteArrayInputStream(archive.zipBytes), temporaryFolder.newFolder("staging"))

        val track = parse((read as GpxParseResult.Success).value.gpxBytes.decodeToString())

        assertThat(track.places.map { Triple(it.name, it.symbol, it.note) })
            .containsExactly(Triple("", "Water", "Beside the hut"))
    }

    @Test
    fun aSharedHikeZipKeepsTheSpringNamedPhotoAndItsPicture() {
        val archive = writeHikeArchive(
            hike = springHike(),
            readPhotoBytes = { JPEG }
        )
        val read = HikeArchiveReader.read(ByteArrayInputStream(archive.zipBytes), temporaryFolder.newFolder("staging"))
        val contents = (read as GpxParseResult.Success).value

        val track = parse(contents.gpxBytes.decodeToString())

        assertThat(track.places.map { it.name to it.note }).containsExactly("Photo" to "Beside the hut")
        val photo = track.photos.single()
        assertThat(photo.archiveHref).isEqualTo("Photos/photo-1.jpeg")
        assertThat(contents.photoFileFor(photo.archiveHref!!)?.readBytes()).isEqualTo(JPEG)
    }

    private fun wpt(latitude: Double, body: String): String = """<wpt lat="$latitude" lon="12.8320">$body</wpt>"""

    private fun parse(xml: String): GpxTrack =
        (GpxParser.parseSingle(xml.encodeToByteArray()) as GpxParseResult.Success).value

    private fun waypoints(vararg wpts: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"OtherApp\" xmlns=\"http://www.topografix.com/GPX/1/1\"")
        append(" xmlns:gpxx=\"http://www.garmin.com/xmlschemas/GpxExtensions/v3\"")
        append(" xmlns:osmand=\"https://osmand.net\">\n")
        wpts.forEach { append(it).append('\n') }
        append("<trk><trkseg>\n")
        append("<trkpt lat=\"47.7184\" lon=\"12.8317\"><time>2026-07-10T08:00:00Z</time></trkpt>\n")
        append("<trkpt lat=\"47.7192\" lon=\"12.8325\"><time>2026-07-10T08:05:00Z</time></trkpt>\n")
        append("</trkseg></trk>\n")
        append("</gpx>\n")
    }

    private fun springHike(): Hike {
        val hikeId = HikeId("spring-named-photo")
        return Hike(
            id = hikeId,
            title = "Thumsee Loop",
            distanceMeters = 500.0,
            dateEpochMillis = START,
            route = listOf(
                RouteCoordinate(47.7180, 12.8310, timestampEpochMillis = START),
                RouteCoordinate(47.7195, 12.8330, timestampEpochMillis = START + 300_000L)
            ),
            places = listOf(
                TrailPoint(
                    id = "spring",
                    hikeId = hikeId,
                    coordinate = GeoCoordinate(47.7187, 12.8321),
                    elevationMeters = 812.5,
                    name = "Photo",
                    symbol = "Water",
                    note = "Beside the hut",
                    osm = TrailPlaceOsm(elementType = "node", elementId = 4242L)
                )
            ),
            photos = listOf(
                HikePhoto(
                    id = "anchored",
                    hikeId = hikeId,
                    capturedAtEpochMillis = START + 60_000L,
                    coordinate = GeoCoordinate(47.7185, 12.8318)
                )
            )
        )
    }

    private companion object {
        val START: Long = Instant.parse("2026-07-10T08:00:00Z").toEpochMilli()
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        const val TIMED = "<time>2026-07-10T08:01:00Z</time>"
    }
}
