package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesPathTileComposerTest {
    private val line = listOf(MvtPoint(100, 100), MvtPoint(900, 900))

    private fun way(vararg properties: Pair<String, MvtValue>): MvtFeature = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = properties.toMap(),
        geometry = MvtGeometryCodec.encodeLines(listOf(line))
    )

    private fun text(value: String) = MvtValue.Text(value)

    private fun tile(vararg layers: Pair<String, List<MvtFeature>>): ByteArray = MapboxVectorTile.encode(
        MapboxVectorTile(layers.associate { (name, features) -> name to MvtLayer(name = name, features = features) })
    )

    private fun paths(bytes: ByteArray?): List<MvtFeature> {
        if (bytes == null || bytes.isEmpty()) return emptyList()
        return MapboxVectorTile.decode(bytes).layers[OpenHikesPathTileComposer.OUTPUT_PATHS]?.features.orEmpty()
    }

    private fun MvtFeature.text(key: String): String? = string(key)

    private fun MvtFeature.minZoom(): Long =
        (properties[OpenHikesPathTileComposer.PROP_MIN_ZOOM] as MvtValue.IntNum).value

    @Test
    fun drawsTheExtrasPathsWithTheirGradeSurfaceAccessAndCrossing() {
        val extras = tile(
            "paths" to listOf(
                way("kind" to text("track"), "tracktype" to text("grade1")),
                way("kind" to text("track"), "tracktype" to text("grade5")),
                way("kind" to text("track")),
                way("kind" to text("footway"), "surface" to text("paved"), "is_bridge" to MvtValue.Bool(true)),
                way("kind" to text("footway"), "surface" to text("unpaved"), "access" to text("no")),
                way("kind" to text("footway"), "is_tunnel" to MvtValue.Bool(true)),
                way("kind" to text("steps")),
                way("kind" to text("bridleway")),
                way("kind" to text("raceway"))
            )
        )

        val drawn = paths(OpenHikesPathTileComposer.composeFromExtras(extras))

        assertThat(drawn.map { it.text("dash") }).containsExactly(
            "solid",
            "dots",
            "dash_dot",
            "fine_dash",
            "dots",
            "dot_dash",
            "steps",
            "dash"
        ).inOrder()
        assertThat(drawn.map { it.boolean("closed") })
            .containsExactly(false, false, false, false, true, false, false, false).inOrder()
        assertThat(drawn.map { it.text("level") })
            .containsExactly("ground", "ground", "ground", "bridge", "ground", "tunnel", "ground", "ground").inOrder()
        assertThat(drawn.map { it.minZoom() }).containsExactly(13L, 13L, 13L, 14L, 15L, 14L, 14L, 13L).inOrder()
    }

    @Test
    fun aPathWithNoAccessIsNeverClosed() {
        assertThat(OpenHikesPathTileComposer.extrasTraits("footway", null, null, access = null)?.isClosed)
            .isFalse()
        assertThat(OpenHikesPathTileComposer.basemapTraits("footway", access = null)?.isClosed).isFalse()
        for (open in listOf("yes", "permissive", "destination", "customers", "designated")) {
            assertThat(OpenHikesPathTileComposer.basemapTraits("track", access = open)?.isClosed).isFalse()
        }
        for (closed in listOf("no", "private", "permit", "agricultural", "forestry")) {
            assertThat(OpenHikesPathTileComposer.basemapTraits("track", access = closed)?.isClosed).isTrue()
        }
    }

    @Test
    fun drawsTheBasemapPathsOnlyWhereTheExtrasDidNotArrive() {
        val basemap = tile(
            "roads" to listOf(
                way("kind" to text("path"), "kind_detail" to text("track"), "min_zoom" to MvtValue.IntNum(13)),
                way(
                    "kind" to text("path"),
                    "kind_detail" to text("path"),
                    "access" to text("private"),
                    "min_zoom" to MvtValue.IntNum(14)
                ),
                way("kind" to text("path"), "kind_detail" to text("steps"), "is_bridge" to MvtValue.Bool(true)),
                way("kind" to text("path"), "kind_detail" to text("pedestrian")),
                way("kind" to text("path"), "kind_detail" to text("platform")),
                way("kind" to text("minor_road"), "kind_detail" to text("residential"))
            )
        )

        assertThat(OpenHikesPathTileComposer.composeFromExtras(null)).isNull()
        assertThat(OpenHikesPathTileComposer.composeFromExtras(ByteArray(0))).isNull()
        assertThat(OpenHikesPathTileComposer.composeFromExtras(byteArrayOf(1, 2, 3))).isNull()
        val drawn = paths(OpenHikesPathTileComposer.composeFromBasemap(basemap))

        assertThat(drawn.map { it.text("kind") }).containsExactly("track", "footway", "steps").inOrder()
        // The basemap keeps no grade or surface: neutral patterns, never a firm or paved look.
        assertThat(drawn.map { it.text("dash") }).containsExactly("dash_dot", "dot_dash", "steps").inOrder()
        assertThat(drawn.map { it.boolean("closed") }).containsExactly(false, true, false).inOrder()
        assertThat(drawn.map { it.text("level") }).containsExactly("ground", "ground", "bridge").inOrder()
        assertThat(drawn.map { it.minZoom() }).containsExactly(13L, 15L, 14L).inOrder()
    }

    @Test
    fun anExtrasTileWithoutPathsLeavesNoneForTheBasemapToStandIn() {
        val extras = tile("pois" to listOf(way("kind" to text("viewpoint"))))

        val composed = OpenHikesPathTileComposer.composeFromExtras(extras)

        assertThat(composed).isNotNull()
        assertThat(paths(composed)).isEmpty()
    }

    @Test
    fun projectsAParentExtrasTileIntoTheTileDrawn() {
        val extras = tile("paths" to listOf(way("kind" to text("footway"))))

        val drawn = paths(
            OpenHikesPathTileComposer.composeFromExtras(
                extrasBytes = extras,
                extrasTile = TileAddress(z = 14, x = 10, y = 10),
                targetTile = TileAddress(z = 15, x = 20, y = 20)
            )
        )

        val points = MvtGeometryCodec.decodeLines(drawn.single().geometry).single()
        assertThat(points).containsExactly(MvtPoint(200, 200), MvtPoint(1800, 1800)).inOrder()
    }

    @Test
    fun readsATrackGradeOnlyFromGrade1ToGrade5() {
        assertThat(OpenHikesPathTileComposer.trackGrade("grade3")).isEqualTo(3)
        assertThat(OpenHikesPathTileComposer.trackGrade("grade9")).isNull()
        assertThat(OpenHikesPathTileComposer.trackGrade("grade")).isNull()
        assertThat(OpenHikesPathTileComposer.trackGrade("3")).isNull()
        assertThat(OpenHikesPathTileComposer.trackGrade(null)).isNull()
    }

    @Test
    fun givesEveryKindSurfaceAndGradeOnePattern() {
        val looks = buildSet {
            for (kind in OpenHikesPathKind.entries) {
                for (surface in OpenHikesPathSurface.entries + listOf(null)) {
                    for (grade in listOf(null, 1, 2, 3, 4, 5)) {
                        add(OpenHikesPathTraits(kind = kind, surface = surface, grade = grade).dash)
                    }
                }
            }
        }
        assertThat(looks).containsExactlyElementsIn(OpenHikesPathDash.entries)
    }
}
