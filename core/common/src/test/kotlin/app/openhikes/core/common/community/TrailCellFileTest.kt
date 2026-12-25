package app.openhikes.core.common.community

import app.openhikes.core.common.routing.PackedFileException
import app.openhikes.core.model.CuratedTrailAssembler
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.RawTrailWay
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.testing.fromRaw
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class TrailCellFileTest {
    @Test
    fun encodesDecodesAndAssemblesCuratedTrails() {
        val relation = RawTrailRelation(
            relationId = 123_456L,
            tags = mapOf(
                "type" to "route",
                "route" to "hiking",
                "name" to "Almbachklamm Trail",
                "osmc:symbol" to "red:white:red_bar",
                "ref" to "411",
                "from" to "Kugelmühle",
                "to" to "Theresienklause",
                "operator" to "DAV Berchtesgaden",
                "website" to "https://example.org/almbach",
                "roundtrip" to "yes"
            ),
            ways = listOf(
                RawTrailWay(
                    role = "",
                    coordinates = listOf(
                        GeoCoordinate(47.6680, 13.0250),
                        GeoCoordinate(47.6740, 13.0190),
                        GeoCoordinate(47.6681, 13.0250)
                    )
                )
            )
        )
        val file = TrailCellFile.fromRaw(listOf(relation))
        val decoded = TrailCellFile.decode(file.encode())
        assertThat(decoded).isEqualTo(file)

        val candidates = TrailCellFile.candidatesIn(
            cells = listOf(decoded),
            boxes = listOf(CuratedTrailBoundingBox(47.66, 13.01, 47.68, 13.03)),
            center = GeoCoordinate(47.67, 13.02)
        )
        val drawn = CuratedTrailAssembler.drawn(candidates, limit = 10)
        assertThat(drawn).hasSize(1)
        val trail = drawn.single()
        assertThat(trail.title).isEqualTo("Almbachklamm Trail")
        assertThat(trail.facts.waymark?.color).isEqualTo(WaymarkColor.RED)
        assertThat(trail.facts.waymark?.ref).isEqualTo("411")
        assertThat(trail.facts.shape).isEqualTo(TrailShape.LOOP)
        assertThat(trail.facts.betweenText).isEqualTo("Kugelmühle – Theresienklause")
        assertThat(trail.facts.websiteUrl).isEqualTo("https://example.org/almbach")
    }

    @Test
    fun rejectsBadMagicOrTrailingBytes() {
        assertThrows(PackedFileException.WrongFormat::class.java) {
            TrailCellFile.decode("NOPE\u0001\u0000\u0000".encodeToByteArray())
        }
        val valid = TrailCellFile.EMPTY.encode()
        assertThrows(PackedFileException.Truncated::class.java) {
            TrailCellFile.decode(valid + byteArrayOf(0x00))
        }
    }
}
