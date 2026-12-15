package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareLayoutTest {
    private val canvas = WalkShareSize(width = 400.0, height = 800.0)
    private val margin = 18.0

    @Test
    fun aFirstCardHasItsFiguresBottomLeftAndItsRouteTopRightWhateverTheirSize() {
        val layout = WalkShareLayout.Standard
        val usableBottom = canvas.height * (1.0 - WalkShareLayout.WORDMARK_BAND)

        assertThat(layout.format).isEqualTo(WalkShareFormat.STORY)
        assertThat(layout.statsStyle).isEqualTo(WalkShareBoxStyle.BARE)
        assertThat(layout.routeStyle).isEqualTo(WalkShareBoxStyle.BARE)
        for (size in listOf(WalkShareSize(100.0, 60.0), WalkShareSize(240.0, 130.0))) {
            val stats = WalkShareLayout.drawnCenter(layout.stats.center, size, canvas)
            val route = WalkShareLayout.drawnCenter(layout.route.center, size, canvas)

            assertThat(stats.x - size.width / 2.0).isWithin(1e-9).of(margin)
            assertThat(stats.y + size.height / 2.0).isWithin(1e-9).of(usableBottom)
            assertThat(route.x + size.width / 2.0).isWithin(1e-9).of(canvas.width - margin)
            assertThat(route.y - size.height / 2.0).isWithin(1e-9).of(margin)
        }
    }

    @Test
    fun theRouteIsDrawnSmallerOnShorterCards() {
        val story = WalkShareArrangement.standard(WalkShareFormat.STORY).route.scale
        val portrait = WalkShareArrangement.standard(WalkShareFormat.PORTRAIT).route.scale
        val square = WalkShareArrangement.standard(WalkShareFormat.SQUARE).route.scale

        assertThat(portrait).isLessThan(story)
        assertThat(square).isLessThan(portrait)
    }

    @Test
    fun eachShapeKeepsItsOwnArrangement() {
        val moved = WalkShareLayout.Standard.withPlacement(
            WalkShareWidget.STATS,
            WalkShareWidgetPlacement(WalkSharePoint(0.4, 0.3), scale = 1.0)
        )

        val square = moved.copy(format = WalkShareFormat.SQUARE)
        assertThat(square.stats).isEqualTo(WalkShareArrangement.standard(WalkShareFormat.SQUARE).stats)
        val grownOnSquare = square.withPlacement(WalkShareWidget.ROUTE, square.route.copy(scale = 1.7))

        val story = grownOnSquare.copy(format = WalkShareFormat.STORY)
        assertThat(story.stats.center).isEqualTo(WalkSharePoint(0.4, 0.3))
        assertThat(story.route).isEqualTo(WalkShareArrangement.standard(WalkShareFormat.STORY).route)
        assertThat(grownOnSquare.square.route.scale).isEqualTo(1.7)
    }

    @Test
    fun togglingEnforcesOneToFourLimitAndMenuOrder() {
        val full = WalkShareLayout.Standard
        assertThat(full.shownStats).hasSize(WalkShareStat.MAXIMUM_SHOWN)
        assertThat(full.toggling(WalkShareStat.DATE)).isEqualTo(full)

        val single = full.copy(shownStats = listOf(WalkShareStat.TIME))
        assertThat(single.toggling(WalkShareStat.TIME)).isEqualTo(single)

        val two = full.copy(shownStats = listOf(WalkShareStat.TIME, WalkShareStat.DISTANCE))
        assertThat(two.toggling(WalkShareStat.ASCENT).shownStats)
            .containsExactly(WalkShareStat.DISTANCE, WalkShareStat.ASCENT, WalkShareStat.TIME)
            .inOrder()
        assertThat(two.toggling(WalkShareStat.DISTANCE).shownStats).containsExactly(WalkShareStat.TIME)
    }

    @Test
    fun theLayoutComesBackAsItWasLeft() {
        val custom = WalkShareLayout.Standard
            .copy(format = WalkShareFormat.SQUARE)
            .withPlacement(WalkShareWidget.STATS, WalkShareWidgetPlacement(WalkSharePoint(0.25, 0.75), scale = 1.4))
            .copy(routeStyle = WalkShareBoxStyle.CARD, lineColor = WalkShareLineColor.BLACK)

        assertThat(WalkShareLayout.decodeJsonOrStandard(custom.encodeJson())).isEqualTo(custom)
    }

    @Test
    fun nothingRememberedOrNothingReadableIsTheStandardLayout() {
        assertThat(WalkShareLayout.decodeJsonOrStandard(null)).isEqualTo(WalkShareLayout.Standard)
        assertThat(WalkShareLayout.decodeJsonOrStandard("")).isEqualTo(WalkShareLayout.Standard)
        assertThat(WalkShareLayout.decodeJsonOrStandard("not a layout")).isEqualTo(WalkShareLayout.Standard)
        assertThat(WalkShareLayout.decodeJsonOrStandard("[1, 2]")).isEqualTo(WalkShareLayout.Standard)
    }

    /**
     * A build before the card had a shape of its own stored two boxes on a card the shape of its
     * screen. Its figures and line color are still the hiker's; its boxes start over.
     */
    @Test
    fun aLayoutAnEarlierBuildRememberedKeepsItsFiguresLineColorAndBoxStyles() {
        val earlier = """
            {"stats":{"center":{"x":0.5,"y":0.27},"scale":1.0},"route":{"center":{"x":0.7,"y":0.72},"scale":1.4},
            "statsStyle":"CARD","routeStyle":"CARD","lineColor":"TRAIL",
            "shownStats":["DISTANCE","ASCENT","TIME","DATE"]}
        """.trimIndent()

        val restored = WalkShareLayout.decodeJsonOrStandard(earlier)

        assertThat(restored.shownStats)
            .containsExactly(WalkShareStat.DISTANCE, WalkShareStat.ASCENT, WalkShareStat.TIME, WalkShareStat.DATE)
            .inOrder()
        assertThat(restored.lineColor).isEqualTo(WalkShareLineColor.TRAIL)
        assertThat(restored.format).isEqualTo(WalkShareFormat.STORY)
        assertThat(restored.story).isEqualTo(WalkShareArrangement.standard(WalkShareFormat.STORY))
        // Both are the hiker's, unlike the bare boxes a new card starts with; only placement resets.
        assertThat(restored.statsStyle).isEqualTo(WalkShareBoxStyle.CARD)
        assertThat(restored.routeStyle).isEqualTo(WalkShareBoxStyle.CARD)
    }

    @Test
    fun aRememberedValueOutsideTheRulesIsBroughtBackInsideThem() {
        val invalid = WalkShareLayout.Standard.copy(
            story = WalkShareLayout.Standard.story.copy(
                route = WalkShareWidgetPlacement(WalkSharePoint(4.0, -2.0), scale = 40.0)
            ),
            square = WalkShareLayout.Standard.square.copy(
                stats = WalkShareWidgetPlacement(WalkSharePoint(0.5, 0.5), scale = 0.0)
            ),
            shownStats = emptyList()
        )

        val restored = WalkShareLayout.decodeJsonOrStandard(invalid.encodeJson())

        assertThat(restored.story.route.scale).isEqualTo(WalkShareWidgetPlacement.MAX_SCALE)
        assertThat(restored.story.route.center).isEqualTo(WalkSharePoint(1.0, 0.0))
        assertThat(restored.square.stats.scale).isEqualTo(WalkShareWidgetPlacement.MIN_SCALE)
        assertThat(restored.shownStats).isEqualTo(WalkShareStat.defaultShown)
    }

    @Test
    fun theLineColorsAreOfferedWhiteTrailBlack() {
        assertThat(WalkShareLineColor.pickerOrder)
            .containsExactly(WalkShareLineColor.WHITE, WalkShareLineColor.TRAIL, WalkShareLineColor.BLACK)
            .inOrder()
    }
}
