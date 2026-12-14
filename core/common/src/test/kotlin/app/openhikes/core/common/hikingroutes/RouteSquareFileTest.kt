package app.openhikes.core.common.hikingroutes

import app.openhikes.core.common.routing.PackedEnvelope
import app.openhikes.core.common.routing.PackedFileException
import app.openhikes.core.common.routing.TrailGraphSquareFile
import app.openhikes.core.model.RouteNetwork
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * A hiking-routes square read and written, and the bytes that must be refused rather than drawn:
 * what arrives here came over a network (ported from the iOS app's `RouteSquareFileTests`).
 *
 * The `.ohrs` fixtures under `fixtures/hikingroutes/` were written by the iOS app's own encoder
 * (`RouteSquareFile.swift` and `PackedBytes.swift` at OpenHikes `e2c3977e`, compiled on their own):
 * [iosSuiteFile] stored, [thumsee] deflated as the tile server's squares are, and the empty square.
 */
class RouteSquareFileTest {
    @Test
    fun theIosSuitesSquareReadsAsIosWroteIt() {
        assertThat(RouteSquareFile.decode(fixture("RouteSquareTests.ohrs"))).isEqualTo(iosSuiteFile)
    }

    @Test
    fun aDeflatedSquareFromTheIosEncoderReadsWhole() {
        val decoded = RouteSquareFile.decode(fixture("RouteSquareThumsee.ohrs"))
        assertThat(decoded).isEqualTo(thumsee)
    }

    @Test
    fun theEmptySquareReadsEmpty() {
        assertThat(RouteSquareFile.decode(fixture("RouteSquareEmpty.ohrs"))).isEqualTo(RouteSquareFile.EMPTY)
    }

    /** The body is what a digest is taken over, so Android must write the very bytes iOS writes. */
    @Test
    fun theBodyIsByteForByteWhatTheIosEncoderWrites() {
        for ((name, file) in listOf("RouteSquareTests.ohrs" to iosSuiteFile, "RouteSquareThumsee.ohrs" to thumsee)) {
            val iosBody = PackedEnvelope.decode(
                fixture(name),
                "OHRS".encodeToByteArray(),
                RouteSquareFile.FORMAT_VERSION
            )
            assertThat(file.encodeBody()).isEqualTo(iosBody)
        }
    }

    @Test
    fun aSquareReadsBackAsItWasWritten() {
        assertThat(RouteSquareFile.decode(iosSuiteFile.encode())).isEqualTo(iosSuiteFile)
        assertThat(RouteSquareFile.decode(thumsee.encode())).isEqualTo(thumsee)
        assertThat(RouteSquareFile.decode(RouteSquareFile.EMPTY.encode())).isEqualTo(RouteSquareFile.EMPTY)
    }

    @Test
    fun theSameSquareAlwaysGivesTheSameBodyWhateverOrderItsTagsComeIn() {
        val shuffled = iosSuiteFile.copy(
            routes = iosSuiteFile.routes.map { route ->
                route.copy(tags = route.tags.entries.reversed().associate { it.toPair() })
            }
        )
        assertThat(shuffled.encodeBody()).isEqualTo(iosSuiteFile.encodeBody())
    }

    @Test
    fun theOtherSetsSquaresAreNotReadAsThisOnes() {
        val graphSquare = TrailGraphSquareFile(ways = emptyList()).encode()
        assertThrows(PackedFileException.WrongFormat::class.java) { RouteSquareFile.decode(graphSquare) }
    }

    @Test
    fun aSquareCutShortIsRefused() {
        val bytes = iosSuiteFile.encode()
        for (length in listOf(0, 3, 6, bytes.size - 1)) {
            assertThrows(PackedFileException::class.java) { RouteSquareFile.decode(bytes.copyOf(length)) }
        }
    }

    @Test
    fun aLineNamingARouteTheSquareDoesNotHoldIsRefused() {
        val broken = iosSuiteFile.copy(lines = listOf(iosSuiteFile.lines[0].copy(routes = listOf(2))))
        assertThrows(PackedFileException.Corrupt::class.java) { RouteSquareFile.decode(broken.encode()) }
    }

    @Test
    fun aPointOffTheEarthIsRefused() {
        val offTheEarth = RouteSquareFile.Point(latitude = 91_000_000, longitude = 0)
        val broken = iosSuiteFile.copy(
            lines = listOf(iosSuiteFile.lines[0].copy(points = listOf(offTheEarth) + iosSuiteFile.lines[0].points))
        )
        assertThrows(PackedFileException.Corrupt::class.java) { RouteSquareFile.decode(broken.encode()) }
    }

    @Test
    fun aNetworkThisBuildDoesNotKnowIsRefused() {
        val withoutLines = iosSuiteFile.copy(lines = emptyList()).encodeBody()
        val body = iosSuiteFile.encodeBody()
        // The first line's network follows the line count, which is where the empty file wrote its zero.
        val networkOffset = withoutLines.size
        val broken = body.copyOf().also { it[networkOffset] = 5 }
        val rebuilt = PackedEnvelope.encode("OHRS".encodeToByteArray(), RouteSquareFile.FORMAT_VERSION, broken)
        assertThrows(PackedFileException.Corrupt::class.java) { RouteSquareFile.decode(rebuilt) }
    }

    @Test
    fun aVersionThisBuildDoesNotReadIsRefused() {
        val future = PackedEnvelope.encode("OHRS".encodeToByteArray(), 2, iosSuiteFile.encodeBody())
        assertThrows(PackedFileException.UnsupportedVersion::class.java) { RouteSquareFile.decode(future) }
    }

    private fun fixture(name: String): ByteArray {
        val path = "/fixtures/hikingroutes/$name"
        val stream =
            requireNotNull(RouteSquareFileTest::class.java.getResourceAsStream(path)) { "Missing fixture $path" }
        return stream.use { it.readBytes() }
    }

    private companion object {
        /** The iOS suite's own square (`RouteSquareFileTests.file`). */
        val iosSuiteFile = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(
                RouteSquareFile.Route(
                    id = 18_722,
                    tags = mapOf(
                        "name" to "Voralpenweg 04",
                        "network" to "nwn",
                        "ref" to "04"
                    )
                ),
                RouteSquareFile.Route(
                    id = 222_517,
                    tags = mapOf("name" to "AV Weg 443", "network" to "lwn", "osmc:symbol" to "red:white:red_bar")
                )
            ),
            lines = listOf(
                RouteSquareFile.Line(
                    network = RouteNetwork.NATIONAL,
                    routes = listOf(0, 1),
                    points = listOf(point(47_591_000, 12_988_000), point(47_592_500, 12_989_250))
                ),
                RouteSquareFile.Line(
                    network = RouteNetwork.LOCAL,
                    routes = listOf(1),
                    points = listOf(
                        point(47_592_500, 12_989_250),
                        point(47_590_000, 12_970_000),
                        point(-33_900_000, -151_200_000)
                    )
                )
            )
        )

        /** A detail square by Thumsee (`routes1_z14_550_771`), as the fixture generator wrote it. */
        val thumsee = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(
                RouteSquareFile.Route(9_001, mapOf("name" to "E4 Alpine", "network" to "iwn", "ref" to "E4")),
                RouteSquareFile.Route(9_002, mapOf("name" to "Maximiliansweg", "network" to "nwn", "ref" to "M")),
                RouteSquareFile.Route(
                    9_003,
                    mapOf(
                        "name" to "Saalachtal",
                        "network" to "rwn",
                        "osmc:symbol" to "red:white:red_bar:412:black",
                        "ref" to "412"
                    )
                ),
                RouteSquareFile.Route(9_004, mapOf("name" to "Thumsee Rundweg", "network" to "lwn", "ref" to "T1")),
                RouteSquareFile.Route(9_005, mapOf("name" to "Seeweg", "osmc:symbol" to "yellow:white:yellow_bar"))
            ),
            lines = listOf(
                line(
                    RouteNetwork.INTERNATIONAL,
                    listOf(0, 1),
                    47.7050 to 12.8000,
                    47.7120 to 12.8150,
                    47.7180 to 12.8300
                ),
                line(
                    RouteNetwork.INTERNATIONAL,
                    listOf(0, 1),
                    47.7300 to 12.8600,
                    47.7230 to 12.8450,
                    47.7180 to 12.8300
                ),
                line(RouteNetwork.NATIONAL, listOf(1, 2), 47.7300 to 12.8600, 47.7360 to 12.8750, 47.7420 to 12.8900),
                line(RouteNetwork.REGIONAL, listOf(2), 47.7420 to 12.8900, 47.7380 to 12.9050, 47.7300 to 12.9200),
                line(
                    RouteNetwork.LOCAL,
                    listOf(3),
                    47.7180 to 12.8300,
                    47.7240 to 12.8250,
                    47.7280 to 12.8350,
                    47.7230 to 12.8450
                ),
                line(RouteNetwork.LOCAL, listOf(3, 4), 47.7230 to 12.8450, 47.7200 to 12.8400),
                line(RouteNetwork.OTHER, listOf(4), 47.7200 to 12.8400, 47.7150 to 12.8420, 47.7100 to 12.8380)
            )
        )

        fun point(latitude: Int, longitude: Int) = RouteSquareFile.Point(latitude = latitude, longitude = longitude)

        fun line(network: RouteNetwork, routes: List<Int>, vararg degrees: Pair<Double, Double>) = RouteSquareFile.Line(
            network = network,
            routes = routes,
            points = degrees.map { (latitude, longitude) ->
                point(Math.round(latitude * 1_000_000).toInt(), Math.round(longitude * 1_000_000).toInt())
            }
        )
    }
}
