package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailStrokeMatcherTest {
    private val a = GeoCoordinate(47.0, 12.0)
    private val b = GeoCoordinate(47.004, 12.0)
    private val c = GeoCoordinate(47.004, 12.006)
    private val d = GeoCoordinate(47.0, 12.006)
    private val nodes = listOf(a, b, c, d).mapIndexed { i, p -> TrailGraphNode(i.toLong(), p.latitude, p.longitude) }

    private fun edge(i: Int, j: Int) = TrailGraphEdge(
        TrailGraphEdgeId(i.toLong(), 0),
        i.toLong(),
        j.toLong(),
        RouteGeometry.distanceMeters(nodes[i].coordinate, nodes[j].coordinate),
        highway = "path"
    )

    private val matcher = TrailStrokeMatcher(
        TrailGraphIndex(TrailGraph(nodes, listOf(edge(0, 1), edge(1, 2), edge(2, 3), edge(3, 0))))
    )

    @Test
    fun keepsTheLongWayAroundTheLakeAndProjectsBothEnds() {
        val stroke = TrailStroke(listOf(a, b, c, d).map { it.copy(longitude = it.longitude + 0.0001) }, 35.0)
        val piece = matcher.match(stroke).pieces.single()
        assertThat(piece.matched).isTrue()
        assertThat(piece.coordinates).containsAtLeast(b, c).inOrder()
        assertThat(RouteGeometry.lengthMeters(piece.coordinates)).isWithin(30.0).of(stroke.lengthMeters)
        assertThat(piece.coordinates.last().longitude).isWithin(0.00001).of(d.longitude)
    }

    @Test
    fun aGapKeepsItsBendsAndJoinsTheMatchedPartOnce() {
        val turn = b.copy(latitude = 47.009)
        val end = turn.copy(longitude = 12.01)
        val pieces = matcher.match(TrailStroke(listOf(a, b, turn, end), 25.0)).pieces
        assertThat(pieces.map { it.matched }).containsExactly(true, false).inOrder()
        assertThat(pieces.first().coordinates.last()).isEqualTo(pieces.last().coordinates.first())
        assertThat(pieces.last().coordinates).hasSize(3)
        assertThat(pieces.last().coordinates.last()).isEqualTo(end)
    }

    @Test
    fun tapIsIgnoredAndWideZoomKeepsTheBendsWithoutClaimingAPath() {
        assertThat(TrailStroke(listOf(a, a.copy(latitude = 47.0001)), 1.0).isLine).isFalse()
        val wide = TrailStroke(listOf(a, b, c, d), 410.0)
        assertThat(matcher.match(wide).pieces.single().matched).isFalse()
        assertThat(wide.samples().size).isAtMost(240)
    }
}
