package app.openhikes.core.common.community

import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrailAssembler
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.RawTrailWay
import app.openhikes.core.testing.fromRaw
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class TrailCellFileNameSearchTest {
    private val valleyCenter = GeoCoordinate(latitude = 47.62, longitude = 12.97)
    private val aroundTheValley = CommunitySearchArea(center = valleyCenter, radiusMeters = 2_500.0)

    private val sisakvirag = relation(
        id = 4_115_849L,
        name = "Sisakvirág tanösvény (Nagykovácsi, Homok-hegy alja – Nagy-Kopasz)",
        from = GeoCoordinate(47.625, 12.975),
        to = GeoCoordinate(47.630, 12.985)
    )
    private val oregTolgy = relation(
        id = 4_115_846L,
        name = "Öreg tölgy erdei tanösvény",
        from = GeoCoordinate(47.6201, 12.9701),
        to = GeoCoordinate(47.6210, 12.9720)
    )
    private val kisHegy = relation(
        id = 77L,
        name = "Tanösvény a Kis-hegyen",
        from = GeoCoordinate(47.635, 12.950),
        to = GeoCoordinate(47.637, 12.955)
    )
    private val corner = relation(
        id = 99L,
        name = "Sarok tanösvény",
        from = GeoCoordinate(47.6405, 12.9995),
        to = GeoCoordinate(47.6410, 13.0000)
    )
    private val farPath = relation(
        id = 120L,
        name = "Far Path",
        from = GeoCoordinate(47.72, 12.97),
        to = GeoCoordinate(47.73, 12.98)
    )

    @Test
    fun matchesAccentFoldedNameAndAssemblesLine() {
        val cell = TrailCellFile.fromRaw(listOf(oregTolgy, sisakvirag))
        val boxes = CuratedTrailQuery.searchBoxes(aroundTheValley)

        val ranked = TrailCellFile.namedCandidatesIn(
            cells = listOf(cell),
            query = "sisakvirag tanosveny",
            area = aroundTheValley,
            boxes = boxes,
            locale = Locale.US
        )
        val trails = CuratedTrailAssembler.drawnInOrder(ranked.map { it.candidate }, limit = 10)

        assertThat(trails.map { it.relationId }).containsExactly(sisakvirag.relationId)
        assertThat(trails.first().title).isEqualTo(sisakvirag.tags["name"])
        assertThat(trails.first().route).hasSize(2)
    }

    @Test
    fun prefixLeadsAheadOfNearestContainsAndHonorsLimit() {
        val cell = TrailCellFile.fromRaw(listOf(sisakvirag, oregTolgy, kisHegy))
        val boxes = CuratedTrailQuery.searchBoxes(aroundTheValley)

        val ranked = TrailCellFile.namedCandidatesIn(
            cells = listOf(cell),
            query = "Tanösvény",
            area = aroundTheValley,
            boxes = boxes,
            locale = Locale.US
        )
        val all = CuratedTrailAssembler.drawnInOrder(ranked.map { it.candidate }, limit = 10)
        val single = CuratedTrailAssembler.drawnInOrder(ranked.map { it.candidate }, limit = 1)

        assertThat(all.map { it.relationId })
            .containsExactly(kisHegy.relationId, oregTolgy.relationId, sisakvirag.relationId)
            .inOrder()
        assertThat(single.map { it.relationId }).containsExactly(kisHegy.relationId)
    }

    @Test
    fun excludesRoutesInBoxCornerAndOutsideAreaAndBlankQuery() {
        val cell = TrailCellFile.fromRaw(listOf(corner, oregTolgy, farPath))
        val boxes = CuratedTrailQuery.searchBoxes(aroundTheValley)

        val tanosveny = TrailCellFile.namedCandidatesIn(
            cells = listOf(cell),
            query = "tanösvény",
            area = aroundTheValley,
            boxes = boxes,
            locale = Locale.US
        )
        assertThat(tanosveny.map { it.candidate.relation.relationId }).containsExactly(oregTolgy.relationId)

        val farMatches = TrailCellFile.namedCandidatesIn(
            cells = listOf(cell),
            query = "far path",
            area = aroundTheValley,
            boxes = boxes,
            locale = Locale.US
        )
        assertThat(farMatches).isEmpty()

        val blankMatches = TrailCellFile.namedCandidatesIn(
            cells = listOf(cell),
            query = " \n ",
            area = aroundTheValley,
            boxes = boxes,
            locale = Locale.US
        )
        assertThat(blankMatches).isEmpty()
    }

    private fun relation(id: Long, name: String, from: GeoCoordinate, to: GeoCoordinate): RawTrailRelation =
        RawTrailRelation(
            relationId = id,
            tags = mapOf("type" to "route", "route" to "hiking", "name" to name),
            ways = listOf(RawTrailWay(role = "", coordinates = listOf(from, to)))
        )
}
